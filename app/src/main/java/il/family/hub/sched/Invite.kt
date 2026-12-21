package il.family.hub.sched

private val INVITE = Regex("""(?<![A-Z0-9])[A-Z0-9]{6,20}-[A-Z0-9]{4,12}(?![A-Z0-9])""")

/**
 * The invitation code (FAMILY-INVITE) inside a text: the code alone, in any case, or the whole invitation message as
 * it was copied from WhatsApp. Null when there is none.
 */
fun inviteCode(text: String): String? {
    val t = text.trim()
    INVITE.matchEntire(t.uppercase())?.let { return it.value }
    // In a whole message the code is in capitals; the download link (small letters) is not a code.
    return INVITE.findAll(t).lastOrNull()?.value
}
