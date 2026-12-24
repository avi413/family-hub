package il.family.hub.sched

import org.json.JSONObject

/** When to leave home for a ride, from a route with expected traffic. Minutes after midnight. */
data class Leave(val leaveMin: Int, val travelMin: Int, val delayMin: Int, val target: Int)

/** Minutes before an activity starts at which the car should arrive (parking, walking in). */
const val DROP_EARLY = 5

/** A ride that needs a drive estimate: there is a place, and someone drives (or nobody was chosen yet). */
fun needsDrive(r: Ride) = r.place.isNotBlank() && drivenRide(r)

/** Someone drives (or nobody was chosen yet), so the ride needs an address. */
fun drivenRide(r: Ride) = r.driver != ALONE && r.driver != NONE && !r.walk && !r.occ.activity.remote()

/** When the car should be there: a few minutes before the start, or at the end for a pickup. */
fun arriveTarget(r: Ride) = if (r.pickup) r.time else r.time - DROP_EARLY

fun leaveOf(r: Ride, travelSec: Int, delaySec: Int): Leave = leaveAt(arriveTarget(r), travelSec, delaySec)

fun leaveAt(target: Int, travelSec: Int, delaySec: Int): Leave {
    val travel = (travelSec + 59) / 60
    return Leave(target - travel, travel, delaySec / 60, target)
}

/** TomTom Routing (calculateRoute v1) answer → travel seconds (with traffic) and the traffic delay in seconds. */
fun parseTomTom(json: String): Pair<Int, Int>? = try {
    val s = JSONObject(json).getJSONArray("routes").getJSONObject(0).getJSONObject("summary")
    s.getInt("travelTimeInSeconds") to s.optInt("trafficDelayInSeconds", 0)
} catch (_: Exception) { null }

/** "🚗 לצאת ב-16:05 · 18 דק׳ נסיעה (כולל 6 עומס)" */
fun leaveText(l: Leave): String =
    "🚗 לצאת ב-${hm(l.leaveMin)} · ${l.travelMin} דק׳ נסיעה" + if (l.delayMin >= 5) " (כולל ${l.delayMin} עומס)" else ""
