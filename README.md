# BT Keyboard + Trackpad

Convierte un teléfono Android (9 o superior) en teclado y trackpad Bluetooth de una laptop con Windows. En la laptop no se instala nada.

- Diseño: [docs/DESIGN.md](docs/DESIGN.md)
- Plan de pruebas: [docs/TEST_PLAN.md](docs/TEST_PLAN.md)

## Instalar

1. Descarga `bt-keyboard-trackpad-apk` de la última ejecución de **Build** en la pestaña Actions y descomprímelo.
2. Abre `app-debug.apk` en el teléfono y permite instalar apps de ese origen.
3. Abre la app, toca **Conectar mi laptop** y sigue los pasos en pantalla.

La distribución elegida en la app (US, LATAM o ES) tiene que ser la misma que está elegida en Windows.

## Compilar

Con JDK 17 o superior y el SDK de Android:

    ./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug

`:core` es Kotlin puro. Sin el SDK de Android, Gradle compila y prueba solo ese módulo.
