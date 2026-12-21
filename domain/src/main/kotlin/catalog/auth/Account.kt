package catalog.auth

data class Account(val id: Long, val login: String, val premium: Boolean, val passwordProtected: Boolean, val streakDays: Int, val loginChangeRequired: Boolean = false, val activeDays: List<String> = emptyList(), val avatarId:String="dino-1", val totalDays: Int = 0)
