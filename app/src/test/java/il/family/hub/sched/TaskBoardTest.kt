package il.family.hub.sched

import il.family.hub.data.ChoreItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TaskBoardTest {
    @Test fun a_picked_category_wins_over_the_words() {
        assertEquals(TaskCat.HOME, taskCat("home", "לקנות חלב"))
        assertEquals(TaskCat.SHOP, taskCat("", "לקנות חלב"))
        assertEquals(TaskCat.SHOP, taskCat("nonsense", "ללכת לסופר"))
    }

    @Test fun words_are_whole_words_with_hebrew_prefixes() {
        assertEquals(TaskCat.SCHOOL, taskCat("", "להתכונן למבחן"))
        assertEquals(TaskCat.SCHOOL, taskCat("", "להביא לבית ספר מחברת"))
        assertEquals(TaskCat.OTHER, taskCat("", "לפתוח תיקייה חדשה"))
        assertEquals(TaskCat.OTHER, taskCat("", ""))
    }

    @Test fun tasks_are_grouped_by_when() {
        assertEquals(TaskGroup.NO_DATE, taskGroup(0, 100, 200))
        assertEquals(TaskGroup.LATE, taskGroup(99, 100, 200))
        assertEquals(TaskGroup.TODAY, taskGroup(200, 100, 200))
        assertEquals(TaskGroup.SOON, taskGroup(201, 100, 200))
    }

    @Test fun a_fence_id_goes_both_ways() {
        assertEquals("abc" to NEAR_OUT, nearTask(nearId("abc", NEAR_OUT)))
        assertNull(nearTask("dl:abc"))
        assertNull(nearTask("tk:x:abc"))
    }

    @Test fun habits_count_within_their_target() {
        val h = Habit("w", "מים", target = 8, step = 1)
        assertEquals(1, habitNext(h, 0, true))
        assertEquals(0, habitNext(h, 0, false))
        assertEquals(8, habitNext(h, 8, true))
        assertEquals(20, habitNext(Habit("r", "קריאה", target = 20, step = 15), 15, true))
        assertEquals(0, habitCount(null))
        assertEquals(0, habitCount(ChoreItem(key = "k", choreKey = "habit:w", date = 1, doneBy = "דנה")))
        assertEquals(5, habitCount(ChoreItem(key = "k", choreKey = "habit:w", date = 1, doneBy = "5")))
    }

    @Test fun a_habit_knows_its_days_and_people() {
        val sunday = LocalDate.parse("2026-12-20").toEpochDay()
        val h = Habit("a", "א", who = "דנה, רון", days = 1)
        assertTrue(h.on(sunday))
        assertFalse(h.on(sunday + 1))
        assertEquals(listOf("דנה", "רון"), h.people(listOf("מיה")))
        assertEquals(listOf("מיה"), Habit("b", "ב").people(listOf("מיה")))
        assertEquals(habitKey("a", 5, "דנה"), habitKey("a", 5, " דנה "))
    }

    @Test fun habit_items_are_not_chores() {
        val item = ChoreItem(key = habitKey("w", 10, "דנה"), choreKey = HABIT_PREFIX + "w", date = 10, assignee = "דנה", doneBy = "3")
        assertTrue(choreOccurrences(emptyList(), listOf(item), 10, 10).isEmpty())
    }

    @Test fun progress_counts_only_what_is_for_today() {
        assertEquals(DayProgress(0, 0), dayProgress(emptyList(), emptyList(), 0, 0))
        val p = dayProgress(listOf(true, false), listOf(true), openDue = 1, doneTasks = 1)
        assertEquals(DayProgress(3, 5), p)
        assertEquals(0.6f, p.part, 0.001f)
        assertFalse(p.all)
        assertTrue(dayProgress(listOf(true), emptyList(), 0, 0).all)
    }
}
