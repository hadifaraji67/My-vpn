package com.example.myvpn

object ErrorTranslator {
    fun translate(error: String?): String {
        val e = error ?: return "خطای ناشناخته"
        return when {
            e.contains("dial failed", true) || e.contains("connection refused", true) ->
                "سرور در دسترس نیست؛ سرور را عوض کنید یا «سرور بعدی» را بزنید"
            e.contains("tls handshake", true) || e.contains("unexpected eof", true) ||
                    e.contains("EOF while reading", true) ->
                "هندشیک TLS شکست؛ پروفایل Fragment را تغییر دهید (ملایم یا شدید)"
            e.contains("context deadline", true) || e.contains("i/o timeout", true) ||
                    e.contains("timeout", true) ->
                "تایم‌اوت شد؛ اینترنت یا سرور مشکل دارد"
            e.contains("no such host", true) || e.contains("no route to host", true) ->
                "آدرس سرور پیدا نشد؛ مشکل DNS یا اتصال به سرور"
            e.contains("certificate", true) || e.contains("x509", true) ->
                "مشکل گواهی SSL؛ ساعت گوشی را بررسی کنید"
            e.contains("network unreachable", true) ->
                "شبکه در دسترس نیست؛ اتصال اینترنت گوشی را چک کنید"
            e.contains("Socket closed", true) || e.contains("Socket is closed", true) ->
                "اتصال بسته شد؛ دوباره تلاش کنید"
            e.contains("SOCKS5 CONNECT failed", true) ->
                "اتصال از طریق سرور شکست خورد؛ سرور دیگری امتحان کنید"
            e.contains("Empty reply", true) ->
                "پاسخ خالی از سرور؛ احتمالاً سرور مرده یا مسدود است"
            e.contains("UnsatisfiedLinkError", true) ->
                "کتابخانه بومی بارگذاری نشد؛ نسخه برنامه را به‌روز کنید"
            e.contains("Permission denied", true) ->
                "دسترسی رد شد؛ مجوز VPN را در تنظیمات اندروید فعال کنید"
            else -> e
        }
    }
}
