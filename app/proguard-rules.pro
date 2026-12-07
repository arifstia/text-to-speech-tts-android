# Aturan R8 untuk build rilis (isMinifyEnabled = true).
# OkHttp sudah menyertakan aturan sendiri; baris ini hanya meredam peringatan
# untuk penyedia TLS opsional yang tidak dipakai di Android.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
