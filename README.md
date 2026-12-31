# BT Keyboard + Trackpad

Convierte un teléfono Android (9 o superior) en teclado y trackpad Bluetooth de una laptop con Windows, o en un control de juegos. En la laptop no se instala nada.

- Diseño: [docs/DESIGN.md](docs/DESIGN.md)
- Diseño del modo control: [docs/DESIGN_CONTROLLER.md](docs/DESIGN_CONTROLLER.md)
- App de prueba Xbox: [docs/DESIGN_XBOX_TEST.md](docs/DESIGN_XBOX_TEST.md)
- Plan de pruebas: [docs/TEST_PLAN.md](docs/TEST_PLAN.md)

## Instalar

1. Descarga `bt-keyboard-trackpad-apk` de la última ejecución de **Build** en la pestaña Actions y descomprímelo.
2. Abre `app-debug.apk` en el teléfono y permite instalar apps de ese origen.
3. Abre la app, toca **Conectar mi laptop** y sigue los pasos en pantalla.

La distribución elegida en la app (US, LATAM o ES) tiene que ser la misma que está elegida en Windows.

## Modo control

Los dos íconos de arriba cambian entre teclado y control. Una laptop vinculada con la versión 1.0 tiene que vincularse una vez más; la app lo indica.

Windows ve un control genérico, no uno de Xbox. En Steam funciona con Steam Input activado para mandos genéricos. Fuera de Steam, los juegos que solo aceptan controles de Xbox no responden.

## Compilar

Con JDK 17 o superior y el SDK de Android:

    ./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug

`:xboxtest` es una app aparte y temporal: comprueba si Windows acepta el teléfono como control de Xbox por Bluetooth LE. No cambia la app principal.

`:core` es Kotlin puro. Sin el SDK de Android, Gradle compila y prueba solo ese módulo.
