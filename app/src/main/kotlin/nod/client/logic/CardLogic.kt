package nod.client.logic

/** Where the fix button of a failed schedule run leads. */
enum class ScheduleRunLink { SERVER, MODELS, USAGE }

object CardLogic {
    fun scheduleRunLink(link: String): ScheduleRunLink? = when (link.trim().lowercase()) {
        "server" -> ScheduleRunLink.SERVER
        "models" -> ScheduleRunLink.MODELS
        "usage" -> ScheduleRunLink.USAGE
        else -> null
    }
}
