package com.example.myvpn

object FragmentProfiles {

    data class Profile(
        val id: String,
        val displayName: String,
        val description: String,
        val packets: String,
        val length: String,
        val interval: String
    )

    val PROFILES = listOf(
        Profile("off", "خاموش", "بدون Fragment (برای شبکه‌های بدون DPI)", "", "", ""),
        Profile("normal", "معمولی", "پیش‌فرض؛ مناسب بیشتر ISPهای ایران", "tlshello", "100-200", "10-20"),
        Profile("soft", "ملایم", "برای اتصال‌های ناپایدار", "1-1", "100-200", "1-1"),
        Profile("severe", "شدید", "برای فیلترینگ شدید / اینترنت ملی", "tlshello", "1-3", "1-3"),
        Profile("aggressive", "تهاجمی", "برای شرایط قطعی و DPI سخت‌گیرانه", "1-5", "1-3", "1-1")
    )

    fun getById(id: String): Profile = PROFILES.find { it.id == id } ?: PROFILES[1]
    fun enabled(id: String): Boolean = id != "off"
}
