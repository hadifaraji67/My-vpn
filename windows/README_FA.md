# MyVPN برای ویندوز

برنامه WinForms (C#) روی .NET Framework؛ هسته Xray و ساخت کانفیگ همان منطق نسخه اندروید است.

| بسته | ویندوز | .NET | هسته Xray |
|---|---|---|---|
| `MyVPN-Win10-11-x64` | 10 / 11 | 4.8 (داخل ویندوز) | `Xray-windows-64` |
| `MyVPN-Win7-8-x64` | 7 SP1 / 8 / 8.1 | 4.5+ | `Xray-win7-64` (Go 1.20) |
| `MyVPN-Win7-8-x86` | 7 SP1 / 8 / 8.1 (32 بیت) | 4.5+ | `Xray-win7-32` |

ساخت: workflow با نام **Build Windows** (`.github/workflows/windows.yml`) سه بسته را می‌سازد و در Releases (به‌صورت prerelease) می‌گذارد.

ساخت دستی روی ویندوز:

```
dotnet build windows/MyVpnWin/MyVpnWin.csproj -c Release -p:Legacy=false   # ویندوز 10/11
dotnet build windows/MyVpnWin/MyVpnWin.csproj -c Release -p:Legacy=true    # ویندوز 7/8
```
سپس `core\xray.exe` و `geoip.dat` و `geosite.dat` را کنار `MyVPN.exe` بگذارید.

قابلیت‌ها: چند اشتراک، لیست کانفیگ‌ها با ⭐ و پینگ، اتصال هوشمند (تست واقعی ۴ کانفیگ هم‌زمان و انتخاب سریع‌ترین)،
پروکسی سیستم با بازگردانی خودکار، آمار ترافیک، سینی سیستم، اجرا با ویندوز، Fragment، و عبور مستقیم ایران.
نسخه بعدی: حالت تونل کل سیستم (Wintun).
