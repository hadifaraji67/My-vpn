package com.example.myvpn

object ErrorTranslator {

    fun translate(error: String?): String {
        val e = error ?: return "خطای ناشناخته"
        return when {
            e.contains("dial failed", true) || e.contains("connection refused", true) ->
                "سرور در دسترس نیست؛ نود را عوض کنید یا «نود بعدی» را بزنید"
            e.contains("tls handshake", true) || e.contains("unexpected eof", true) ||
                    e.contains("EOF while reading", true) ->
                "هندشیک TLS شکست؛ پروفایل Fragment را تغییر دهید (ملایم یا شدید) یا SNI را چک کنید"
            e.contains("context deadline", true) || e.contains("i/o timeout", true) ||
                    e.contains("timeout", true) ->
                "تایم‌اوت شد؛ اینترنت یا نود مشکل دارد"
            e.contains("no such host", true) || e.contains("no route to host", true) ->
                "آدرس سرور پیدا نشد؛ مشکل DNS یا اتصال به سرور"
            e.contains("certificate", true) || e.contains("x509", true) ->
                "مشکل گواهی SSL؛ ساعت گوشی را بررسی کنید"
            e.contains("network unreachable", true) ->
                "شبکه در دسترس نیست؛ اتصال اینترنت گوشی را چک کنید"
            e.contains("Socket closed", true) || e.contains("Socket is closed", true) ->
                "اتصال بسته شد؛ دوباره تلاش کنید"
            e.contains("SOCKS5 CONNECT failed", true) -> {
                when {
                    e.contains("host unreachable", true) || e.contains("network unreachable", true) ->
                        "نود به مقصد دسترسی ندارد؛ نود دیگری امتحان کنید"
                    e.contains("connection refused", true) ->
                        "سرور مقصد اتصال را رد کرد"
                    e.contains("not allowed", true) ->
                        "اتصال به مقصد مسدود شده است"
                    else -> "اتصال از طریق نود شکست خورد"
                }
            }
            e.contains("Empty reply", true) ->
                "پاسخ خالی از سرور؛ احتمالاً نود مرده یا مسدود است"
            e.contains("UnsatisfiedLinkError", true) ->
                "کتابخانه بومی بارگذاری نشد؛ نسخه برنامه را به‌روز کنید"
            e.contains("Permission denied", true) ->
                "دسترسی رد شد؛ مجوز VPN را در تنظیمات اندروید فعال کنید"
            else -> e
        }
    }
}
