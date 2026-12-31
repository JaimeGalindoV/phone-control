# BT Keyboard + Trackpad: plan de pruebas, v3

Fecha: 2026-12-31. Base: `docs/DESIGN.md` v2.1, **aprobado por QA**, criterios AC-1 a AC-26 (sección 10). La versión anterior del plan está en `docs/archive/TEST_PLAN_v1.md`. El build 1.0.1 (teclado y mouse) está aceptado; los resultados están en `docs/reports/`. La sección 8 cubre el modo control de `docs/DESIGN_CONTROLLER.md` v1.2, también aprobado por QA; el build 1.1.0 sigue la v1.1.

## 1. Dónde se prueba cada criterio

Niveles:
- **JVM**: pruebas JUnit 4 en `:core`. No necesitan el SDK de Android.
- **BUILD**: necesita compilar `:app`. Incluye revisar el manifiesto y los recursos, y abrir la app en un emulador o en cualquier teléfono, sin laptop.
- **DEVICE**: solo con el teléfono y la laptop reales de Jaime.

| AC | JVM | BUILD | DEVICE | Pruebas |
|---|---|---|---|---|
| AC-1 Descriptor | ✔ | | Windows lo acepta | J-HID, D-01 |
| AC-2 Tablas | ✔ | | | J-LAY |
| AC-3 ASCII | ✔ | | | J-LAY |
| AC-4 Español y símbolos | ✔ | | D-05 | J-TXT |
| AC-5 Caps Lock | ✔ | | D-07 | J-TXT |
| AC-6 Códigos Alt | ✔ | | D-06 | J-ALT |
| AC-7 Texto omitido | ✔ | | | J-MIR |
| AC-8 TextMirror | ✔ | | D-05 | J-MIR |
| AC-9 Backspace | ✔ | B-KEY | D-08 | J-SES |
| AC-10 Gestos | ✔ | | D-10 | J-GES, J-SES |
| AC-11 Sin saltos | ✔ | | D-10 | J-GES |
| AC-12 Aceleración | ✔ | | D-10 | J-ACC |
| AC-13 Scheduler | ✔ | | | J-SCH |
| AC-14 `releaseAll` | ✔ | B-LIFE | D-09 | J-SCH, J-SES |
| AC-15 Reducer | ✔ | | D-04 | J-CON |
| AC-16 Primer enlace | | | ✔ | D-02 |
| AC-17 Reapertura | | | ✔ | D-03 |
| AC-18 Texto en Windows | | | ✔ | D-05 |
| AC-19 Trackpad en Windows | | | ✔ | D-10 |
| AC-20 Sin solapes | | ✔ | D-11 | B-UI |
| AC-21 Modificadores | ✔ | B-KEY | D-12 | J-LAT, J-SES |
| AC-22 Textos y controles | | ✔ | | B-RES |
| AC-23 Manifiesto y logs | | ✔ | | B-MAN |
| AC-24 Pantallas de error | transiciones | ✔ | D-04 | J-CON, B-ERR |
| AC-25 Envíos fallidos | ✔ | | | J-SCH, J-CON |
| AC-26 Pantalla encendida y Change laptop | ✔ | | D-02, D-04 | J-CON |

Resumen: 18 criterios tienen pruebas JVM completas de su lógica (AC-1 a AC-15, AC-21, AC-25 y AC-26); varios se confirman además en los dispositivos. AC-24 se reparte entre niveles. AC-20, AC-22 y AC-23 necesitan el build. AC-16 a AC-19 solo se pueden aprobar con el teléfono y la laptop.

**Nivel BUILD:** `dl.google.com`, necesario para compilar `:app`, ya responde desde el entorno en la nube (comprobado el 2026-12-31). Todavía no se ha compilado la app ahí.

## 2. Qué ya se verificó en la especificación

Con un script sobre el texto de `DESIGN.md`:
- El descriptor de 2.2 tiene 134 bytes, las colecciones cierran bien y los reportes miden 8 y 5 bytes de entrada y 1 de salida.
- En 4.2 ningún carácter está asignado dos veces en un mismo layout. `q`/`e` aparecen en la tabla y en la regla 3, con el mismo usage.
- Todo el ASCII imprimible está cubierto en los tres layouts. El único que falta en una tabla es `~` en ES_ES, que usa Alt a propósito.
- Los 27 códigos CP1252 80-9F de 4.4 son correctos.

No verificado: que las tablas coincidan con los layouts reales de Windows. Lo prueba D-05.

## 3. Estado de los hallazgos

- G-01 a G-18, sobre la v1: resueltos. La sección 11 de `DESIGN.md` dice cómo. El texto original está en `docs/archive/TEST_PLAN_v1.md`.
- Los 11 puntos sobre la v2 (`docs/reviews/DESIGN_v2_QA.md`): resueltos en la v2.1.
- Quedan cuatro aclaraciones de redacción que no bloquean (`docs/reviews/DESIGN_v2.1_QA.md`). Este plan ya usa la lectura indicada ahí.

## 4. Pruebas JVM (`:core`)

Reglas: una clase de prueba por archivo, tablas de casos con datos escritos a mano y no copiados del código. Las aleatorias usan semilla fija e imprimen la semilla al fallar.

### J-HID (AC-1)
1. `HidDescriptor.BYTES` igual a los 134 bytes de 2.2.
2. Un parser de la prueba confirma colecciones balanceadas, Report IDs 1 y 2, y tamaños 8/5/1 bytes.
3. `Reports.keyboard`: byte 1 en cero, tecla en `k1`, resto en cero. `Reports.mouse`: orden de bytes, negativos en complemento a dos, límite en ±127 (casos 127, 128, -127, -128).
4. `HostLeds.parse`: vacío → null; `[02]` → Caps; `[01]` → NumLock; `[01 02]` → Caps; bits 3-7 ignorados.

### J-LAY (AC-2, AC-3)
1. Cada celda de 4.2: carácter → usage, modificador y tecla muerta. Son 42 entradas en US, 52 en ES_LATAM y 56 en ES_ES.
2. a-z y A-Z en los tres layouts, con `letter=true`.
3. Ninguna pulsación produce dos caracteres distintos, y ningún carácter tiene dos pulsaciones.
4. U+0020 a U+007E tienen pulsaciones o código Alt en los tres.
5. `forLocale`: es-ES → ES_ES; es-MX, es-US y es sin país → ES_LATAM; en-US, pt-BR y vacío → US.
6. `Cp1252.byteOf`: los 27 de 80-9F, A0-FF completos, y null para 81, 8D, 8F, 90, 9D, controles y emoji.

### J-TXT (AC-4, AC-5)
Resultados esperados (S = Shift, G = AltGr, `Alt n` = código Alt):

| Carácter | US | ES_LATAM | ES_ES |
|---|---|---|---|
| á / Á | Alt 0225 / 0193 | 2F, 04 / 2F, S+04 | 34, 04 / 34, S+04 |
| é / É | Alt 0233 / 0201 | 2F, 08 / 2F, S+08 | 34, 08 / 34, S+08 |
| í / Í | Alt 0237 / 0205 | 2F, 0C / 2F, S+0C | 34, 0C / 34, S+0C |
| ó / Ó | Alt 0243 / 0211 | 2F, 12 / 2F, S+12 | 34, 12 / 34, S+12 |
| ú / Ú | Alt 0250 / 0218 | 2F, 18 / 2F, S+18 | 34, 18 / 34, S+18 |
| ü / Ü | Alt 0252 / 0220 | S+2F, 18 / S+2F, S+18 | S+34, 18 / S+34, S+18 |
| ñ / Ñ | Alt 0241 / 0209 | 33 / S+33 | 33 / S+33 |
| ¿ | Alt 0191 | 2E | S+2E |
| ¡ | Alt 0161 | S+2E | 2E |
| @ | S+1F | G+14 | G+1F |
| # | S+20 | S+20 | G+20 |
| € | Alt 0128 | Alt 0128 | G+08 |

1. La tabla completa, expandida a frames.
2. Las 40 combinaciones de tecla muerta y vocal de 4.3 en los dos layouts en español, y cada acento solo seguido de espacio (2C).
3. ý, ÿ, ã, õ por Alt en los tres.
4. Caps activo: invierte a-z, ñ, ç y la vocal tras tecla muerta. No cambia dígitos, símbolos, teclas muertas, AltGr ni códigos Alt. Caps desconocido equivale a apagado.
5. `\n` → 28, `\t` → 2B, espacio y U+00A0 → 2C, `\r` → nada.
6. `chord`: `c`+Ctrl → `(01,06)` y suelta; `@`+Ctrl en ES_LATAM suma AltGr; `á` → null en los tres.
7. `key(usage, mods, count)` da `count` pares de presionar y soltar.
8. `shifted`: `á` → `Á`, `ñ` → `Ñ`, `1` → `!`, ÿ → Ÿ en los tres layouts; `ß`, `µ`, `´` y un carácter con AltGr quedan igual. Con Caps activo, la letra llega en mayúscula.
9. `a` + U+0301: escribe `a` y reporta U+0301 como omitido.

### J-ALT (AC-6)
1. ñ en US: `(04,0) (04,62)(04,0) (04,5A)(04,0) (04,5C)(04,0) (04,59)(04,0) (0,0)`.
2. NumLock apagado y conocido: un toque de 53 antes del primer código; `ññ` lo toca una sola vez.
3. NumLock encendido o desconocido: ningún toque.
4. Un nuevo reporte de LED "apagado" permite otro toque. `onLeds(null)` vuelve a desconocido.
5. `forgetNumLock()` vuelve al último LED recibido: si estaba apagado, el siguiente código toca NumLock otra vez.

### J-MIR (AC-7, AC-8, parte de AC-9)
Un simulador de campo de texto aplica las operaciones y se compara con el texto escribible y el cursor del buffer.
1. Escribir letra por letra, corregir palabra, sustituir en medio, borrar todo, y mover el cursor sin cambiar texto.
2. Emoji antes, en medio y después del cambio; emoji que comparten el primer surrogate (😀 → 😁). Nunca se parte un par.
3. Letras repetidas (`aaa` → `aa`) con el cursor en cada posición. U+00A0 se compara como espacio y `\r` cuenta 0.
4. Cambios de solo caracteres omitidos → ninguna operación, y nunca una operación con conteo cero.
5. 10 000 secuencias aleatorias de 50 ediciones con letras, acentos, CP1252, emoji y saltos de línea.
6. `reset()` no emite nada, y la siguiente edición parte de vacío.
7. Omitidos: `TextTranslator.text` los reporta y su conteo coincide con `Typable.isTypable`.
8. Backspace repetido: n veces → n pares de frames.

### J-GES (AC-10, AC-11)
Cada umbral se prueba justo debajo, en el valor y justo encima.

| Umbral | Valores |
|---|---|
| TAP_MAX | 199, 200, 201 ms |
| TAP_SLOP | 5.9, 6.0, 6.1 dp |
| LATE_SLOP, a los 250 ms | 1.4, 1.5, 1.6 dp |
| DRAG_WINDOW | 179, 180, 181 ms |
| TWO_TAP_MAX | 299, 300, 301 ms |
| TWO_SLOP | 7.9, 8.0, 8.1 dp |
| V_NOTCH / H_NOTCH | 19.9, 20.0, 20.1 / 29.9, 30.0, 30.1 dp |
| Eje de scroll | \|dx\| = 1.5·\|dy\| exacto → vertical; algo más → horizontal |

1. Clic, doble clic, triple clic, arrastre, y segundo toque largo sin mover, con la secuencia exacta de botones.
2. Clic derecho: sin botón izquierdo; no ocurre si el primer dedo ya se movía ni si hubo un tercer dedo.
3. Segundo dedo en la ventana de arrastre: suelta el izquierdo antes que nada. Durante un arrastre: suelta y no hay clic derecho.
4. Scroll natural y normal en los cuatro sentidos, con fracciones acumuladas y eje fijo.
5. 2 → 1 dedos, con cada dedo levantado primero: cero acciones hasta soltar todo. Si vuelve el segundo, línea base nueva, mismo eje y fracción pendiente; si el eje no estaba fijado, vuelve a aplicarse TWO_SLOP. Ya no puede ser clic derecho.
6. 3 o más dedos: nada hasta soltar todo.
7. CANCEL desde cada estado: ningún botón queda presionado y `deadline()` es null.
8. `onTouch` con un deadline vencido y sin `onTimeout` previo da el mismo resultado que con él.
9. Aleatoria: cada `ButtonDown` termina con su `ButtonUp`, y ningún `Move` supera el desplazamiento real de ese evento.
10. El evento que cruza un slop no emite nada, al mover, arrastrar y hacer scroll. Un dedo a 4 dp a los 200 ms empieza a mover en el primer evento posterior.
11. `endTapWindow()` suelta el botón solo si esperaba la ventana de arrastre; con el segundo dedo apoyado no hace nada. Tras `reset()`, el resto del toque se ignora.

### J-ACC (AC-12)
1. v ≤ 0.05 → 1.2; v ≥ 1.0 → 3.2; punto medio v = 0.525 → 2.2.
2. Suavizado: la primera muestra fija v y la segunda promedia. dt 0 → 1 ms; dt 500 → 50 ms.
3. 100 movimientos de 0.1 dp a velocidad lenta suman 12 cuentas (±1). El resto se borra con `reset()`.
4. El signo se conserva en las cuatro direcciones, y un eje en cero sigue en cero.
5. Las cinco sensibilidades escalan de forma lineal.

### J-SCH (AC-13, parte de AC-14)
1. Movimientos de 127, 128, 300, -300 y (500, -3): la suma es exacta y ningún reporte pasa de ±127. Lo mismo con scroll.
2. Un tick da como máximo un reporte de teclado y uno de mouse.
3. Dos letras iguales seguidas conservan la liberación intermedia.
4. "Texto, clic, texto" sale en ese orden. Mover, presionar, mover, soltar conserva el orden.
5. Presionar y soltar juntos quedan separados por al menos 24 ms según `nowMs` (23 y 24), también tras una pausa sin ticks. Si el botón se reintentó, cuenta desde la última entrega.
6. La repetición sale a los 32 ms y una sola vez; si llega una tecla antes, el plazo se reinicia; incluye los modificadores fijados.
7. Sin trabajo, `hasWork()` es falso y `tick` no da nada.
8. `releaseAll` a mitad de una letra, un código Alt, un arrastre y un modificador fijado: dos reportes en cero y cola vacía. `releaseMouse` no toca el teclado. `clear` no emite nada.
9. `setHeldModifiers`: teclas anteriores con los modificadores viejos y posteriores con los nuevos; precede a un clic posterior; repetir el mismo valor no agrega nada.
10. Envío fallido: el mismo reporte en los 3 ticks siguientes y nada más de ese ID. Éxito en el tercero → `NONE` y la cuenta vuelve a cero. Fallo en el tercero → `GIVE_UP`.
11. Reporte en cero fallido: sale en cada tick, y teclas, modificadores, movimientos, scroll y botones se descartan. Éxito → `RECOVERED` una vez, solo cuando ya no queda ninguno de los dos IDs. A 1999 ms sigue; a 2000 ms → `STALLED` una vez. Nunca `GIVE_UP`. `clear()` lo termina.
12. Aleatoria: al vaciar la cola, el último reporte de cada ID es cero, o solo los modificadores fijados.

### J-SES (`InputSession`: AC-9, AC-14, AC-21, parte de AC-10)
Con `InputSink` e `InputUi` falsos que registran las llamadas.
1. `backspaceKey`: buffer vacío o cursor al inicio → envía Backspace y da false; texto antes del cursor o selección → true sin enviar nada; con modificador → atajo y Reset; sin conexión → false y nada enviado.
2. `backspace(n)`: 1, 32 y 33 (envía 32). Backspace mantenido con buffer vacío envía uno por repetición.
3. Reset, un caso por cada causa de la sección 5. Con el buffer ya vacío no pide `resetBuffer`; una flecha mantenida no reinicia el teclado.
4. Ctrl, Alt o Win con un carácter: atajo. Con una palabra: nada enviado, modificadores intactos y Reset. Carácter sin pulsación única: aviso y se consume el de un uso.
5. Solo Shift, de un uso y fijado: `á` → `Á`, palabra completa, `1`, Enter. Fijado: `heldModifiers(0)` antes del texto y restaurado después.
6. Ctrl+C, Alt+Tab, Win solo, Ctrl+Backspace y Shift+Enter. Una tecla repetida conserva los modificadores de la primera pulsación.
7. Tecla, `tapModifier` y `lockModifier` dentro de los 180 ms tras un tap: el botón se suelta primero.
8. `releaseAll()`: espejo, modificadores, gesto, resto del puntero y NumLock olvidados, y la pantalla avisada.
9. Sin conexión: nada se envía ni se guarda para después.
10. `type()` con un modificador activo: lo apaga, escribe y hace Reset.

### J-LAT (parte de AC-21)
1. OFF → ONCE → OFF; pulsación larga → LOCKED; toque → OFF.
2. Win dos veces → `tap` da true y queda OFF. Los demás dan false.
3. `consumeOnce` quita ONCE y conserva LOCKED. `active()` une ambos y `locked()` solo los fijados.

### J-CON (AC-15, AC-25, AC-26, transiciones de AC-24)
Se comprueban fase, efectos y temporizadores. Una prueba por cada salida de cada fila de 3.4, y además:
1. Primer enlace con Bluetooth encendido y apagado; el permiso y la visibilidad se piden una sola vez.
2. Registro y visibilidad en ambos órdenes. Diálogo rechazado desde cada fase. Resultado concedido después de `Stopped` y `Started`: el enlace continúa.
3. Registro fallido: esperas de 300, 800 y 2000 ms, y BUSY al fallar el cuarto intento. `Register` desde `proceed` arranca PROXY_TIMEOUT; reintentos y desregistro inesperado, REGISTER_TIMEOUT. Proxy: 5 s → UNSUPPORTED. Un registro posterior vuelve a tener los tres reintentos.
4. Conexión: tres fallos por cada causa (rechazo, desconexión, 8 s), con esperas de 1 y 3 s → UNREACHABLE, y luego cada 10 s.
5. Bluetooth apagado desde cada fase, con y sin laptop recordada, y con `pairingWanted`.
6. `Unbonded` de la laptop recordada → SETUP con aviso y nombre; de otro dispositivo → sin cambios.
7. `HostConnected` desde cada fase registrada; se comprueban todos los campos que deja. Un equipo no permitido, también estando CONNECTED, recibe `Disconnect` y no cambia nada. `HostDisconnected` de otra dirección se ignora; el de la laptop conectada siempre lleva a CONNECTING.
8. Permiso denegado, bloqueado, y revocado a mitad de sesión.
9. `RetryTapped` en sus cinco fases. Change laptop y Pair again. BUSY y UNSUPPORTED: cada evento que las abandona y, para los demás, que la fase no cambia; Retry con Bluetooth apagado → BT_OFF.
10. Un temporizador viejo que llega tarde no cambia nada. `Stopped` cancela todos.
11. Aleatoria: ninguna secuencia de eventos lanza una excepción, CONNECTED siempre tiene `target`, y `pairingWanted` nunca coincide con `remembered` ni `target`.
12. Segundo enlace en la misma sesión tras cada final posible del primero: siempre vuelve a pedir visibilidad.
13. `Bonded`: 3 s de gracia, `HostDisconnected` ignorado en ese lapso, y DISCOVERABLE cancelado.
14. Tras Change laptop, la anterior nunca llega a CONNECTED por sí sola: recibe `Disconnect`. Tampoco después de `Stopped` y `Started`, donde ni siquiera se emite `Register` hasta un toque.
15. `SendStalled` en CONNECTED: `Disconnect`, CONNECTING y reintento a 1 s; el `HostDisconnected` resultante no cuenta. En otras fases se ignora.
16. Desregistro inesperado con y sin objetivo.
17. `keepScreenOn` en cada fase, y en STARTING con y sin `pairingWanted`.

## 5. Pruebas con el build de Android, sin laptop

| ID | Qué se comprueba | AC |
|---|---|---|
| B-MAN | El manifiesto **fusionado** tiene solo los 4 permisos y `maxSdkVersion=30` en los dos antiguos; sin INTERNET, ubicación ni scan; `allowBackup=false`; `uses-feature`. Sin `Log` ni `println` con texto escrito. Al teclear `qa-secreto-123`, no aparece en logcat | AC-23 |
| B-RES | Cada texto existe en `values` y `values-es`, sin textos fijos en el código ni `%1$s` perdidos. Ningún texto fuera de 3.5. Controles de al menos 48 dp y con etiqueta. TalkBack anuncia `off`, `next key`, `locked` y ofrece clic izquierdo y derecho | AC-22 |
| B-UI | Teclado y trackpad no se solapan, en vertical y horizontal, con navegación por gestos y por botones, en API 28, 30 y 35. El teclado se oculta y vuelve con un toque. Con menos de 96 dp se oculta primero la barra y luego la fila, y el botón de teclado sigue accesible. Girar no recrea la Activity | AC-20 |
| B-KEY | Adaptador de `:app` hacia `InputSession`: letra, autocorrección, deslizar, borrar con buffer vacío, con el cursor al inicio y con selección, Enter, teclado físico, Exact typing, llamadas dentro de un batch. Repetición a los 400/50 ms | AC-9, AC-21 |
| B-LIFE | `onPause`, pérdida de foco y menú abierto llaman a `releaseAll`. Al salir y volver rápido, un aviso del registro anterior no altera el nuevo. Un diálogo del sistema no desregistra la app; salir de ella sí | AC-14 |
| B-ERR | UNSUPPORTED, BUSY, BT_OFF, permiso denegado y UNREACHABLE, forzadas con un estado falso: texto correcto y botón que emite su evento | AC-24 |
| B-PREF | Tras cerrar y abrir se conservan layout, velocidad, desplazamiento natural, Exact typing y aviso visto. Ningún archivo guarda texto escrito | sin AC |

## 6. Pruebas con el teléfono y la laptop

**Antes de empezar**, anotar: modelo y versión de Android, versión de Windows, app de teclado, layout elegido en Windows, y si el teléfono ya estaba enlazado con la laptop. Si lo estaba, quitarlo primero.

Orden recomendado. Si D-01 o D-02 falla, no tiene sentido seguir.

| ID | Pasos | Se aprueba si | AC |
|---|---|---|---|
| D-01 | Abrir la app y tocar "Conectar mi laptop" | No aparece "Este teléfono no permite…". Es la prueba decisiva: hay teléfonos que no ofrecen esta función | riesgo base |
| D-02 | Primer enlace desde cero, siguiendo solo las instrucciones de la pantalla. Repetir con Bluetooth apagado y dejando pasar 2 minutos en la laptop. Después, quitar el teléfono solo en Windows y volver a enlazar | Un toque y dos diálogos como máximo antes de los pasos en Windows. El teclado se abre solo. La pantalla no se apaga. Windows muestra el teléfono como dispositivo de entrada | AC-16, AC-26 |
| D-03 | Cerrar la app y abrirla con la laptop despierta, 5 veces | Conecta sin tocar nada, normalmente en menos de 10 s. Anotar los tiempos | AC-17 |
| D-04 | Apagar el Bluetooth del teléfono y el de la laptop, suspender la laptop, quitar el teléfono en Windows, negar el permiso, usar Change laptop | Cada caso muestra su pantalla y se recupera con su botón. La laptop anterior no se reconecta sola, tampoco al reabrir la app | AC-24, AC-15, AC-26 |
| D-05 | En el Bloc de notas, con el layout correcto, enviar la línea de prueba y el párrafo de abajo, tocando y deslizando | El texto llega idéntico. Repetir por cada layout que Jaime use | AC-18 |
| D-06 | Escribir `€ ñ ý “ ”` con layout US y NumLock encendido, apagado y recién conectado. Probar Bloc de notas, navegador y terminal | Llegan bien. Esto comprueba el punto **[device]** de 4.4 | AC-6 |
| D-07 | Activar Caps Lock en la laptop antes y después de conectar, y escribir `añá 1.` | Llega igual que en el teléfono. Anotar si Windows informa el LED al conectar | AC-5 |
| D-08 | Tras un clic, mantener Backspace 3 s sobre texto que ya estaba | Borra de forma continua y para al soltar | AC-9 |
| D-09 | Salir de la app con Ctrl fijado, a mitad de un arrastre y mientras se escribe | En la laptop no queda ninguna tecla ni botón presionado | AC-14 |
| D-10 | Mover despacio y rápido, clic, doble clic, arrastrar una ventana, seleccionar texto, clic derecho, scroll en ambos ejes | Todo responde, sin saltos ni clics accidentales en 2 minutos de uso | AC-19 |
| D-11 | Usarla en vertical y horizontal, ocultar y mostrar el teclado | Sin solapes, y vuelve con un toque | AC-20 |
| D-12 | Ctrl+C y Ctrl+V, Alt+Tab, Alt fijado + Tab varias veces, Win solo, Ctrl+Backspace, Shift+Enter, Shift y `á` | Cada atajo hace lo esperado | AC-21 |
| D-13 | Escribir y mover el cursor durante 10 minutos seguidos | Sin letras perdidas o repetidas, ni retraso molesto. Es un criterio de percepción: la especificación no fija un límite | sin AC |

Párrafo para D-05:

> El niño pidió 3 cafés: ¿cuánto cuesta el de Ángel? ¡Qué pingüino más ágil! Escribe a ana_lopez@correo.com (50% + IVA) y revisa C:\datos\año #7.

## 7. Cuándo se aprueba una versión

- **`:core` listo:** todas las pruebas JVM pasan.
- **APK lista para Jaime:** además pasan B-MAN, B-RES, B-UI, B-KEY, B-LIFE y B-ERR. Así no pierde tiempo con errores que se ven sin laptop.
- **v1 aprobada:** AC-1 a AC-26 pasan y no quedan errores graves abiertos.

Es **grave** todo lo que deje una tecla o botón presionado, escriba algo distinto de lo tecleado, impida conectar o exponga texto escrito.

Cada error se reporta con: versión, prueba, pasos, resultado esperado, resultado real, y modelo o versión de Windows si aplica. Tras una corrección se repite la prueba que falló y las de su mismo grupo.

## 8. Modo control (`DESIGN_CONTROLLER.md` v1.2)

| AC | JVM | BUILD | DEVICE | Pruebas |
|---|---|---|---|---|
| C-1 Descriptor | ✔ | | P-D2 | P-HID |
| C-2 Reporte 3 | ✔ | | P-D2 | P-HID |
| C-3 `PadScheduler` | ✔ | | | P-SCH |
| C-4 Envíos fallidos | ✔ | | | P-SCH |
| C-5 Posiciones | ✔ | | | P-LAY |
| C-6 Toque | ✔ | | P-D2 | P-TOQ |
| C-7 Todo suelto al levantar | ✔ | | | P-TOQ |
| C-8 Soltar al cambiar | ✔ | ✔ | P-D5 | P-TOQ, P-APP |
| C-9 "Un paso más" | | ✔ | P-D1 | P-APP |
| C-10 Teclado intacto | ✔ | | P-D1 | todas las J-* y B-* |
| C-11 `joy.cpl` | | | ✔ | P-D2 |
| C-12 Steam | | | ✔ | P-D3 |
| C-13 10 minutos | | | ✔ | P-D4 |
| C-14 Textos y permisos | | ✔ | | P-APP |

### JVM
**P-HID.** Bytes 0-133 idénticos a los de 2.2, total 232, colecciones balanceadas, reporte 3 de 13 bytes y reportes 1 y 2 sin cambios. `toReport`: cada campo por separado en su byte y bit; ejes en 0, 1, -1, ±32767 y fuera de rango; hat de 0 a 8; neutro = 13 ceros.

**P-SCH.**
1. Presionar y soltar entre dos ticks: 32 ms presionado (31 y 32). Doble toque: 16 ms suelto entre ambos (15 y 16).
2. Lo mismo mientras una palanca cambia en cada tick: el botón se suelta a tiempo y la palanca no se retrasa.
3. El plazo cuenta desde el primer envío correcto: con 3 fallos previos, empieza en el cuarto.
4. Dos botones a la vez, uno esperando: el otro no se retrasa. Hat: cambio de dirección inmediato, y vuelta a ninguno 32 ms después del último cambio.
5. Sin cambios no se envía nada, salvo una repetición a los 32 ms. Palancas: solo sale el valor más nuevo.
6. Fallo: el tick siguiente lleva el estado actual. 1999 y 2000 ms → `STALLED` una vez; un éxito intermedio reinicia la cuenta. Nunca `GIVE_UP` ni `RECOVERED`.
7. `releaseAll` a mitad de todo: neutro, y se reenvía si falla. `clear` no envía nada.
8. Aleatoria: ninguna pulsación se pierde, y al final el último reporte coincide con el último estado pedido.

**P-LAY.** A 640×360, 800×360, 844×380, 915×412 y 960×600: todo dentro del área, nada dibujado se encima, `k` nunca pasa de 1.35 y el bloque queda centrado si sobra altura. `hit` en el centro de cada control, en su borde y fuera; en las zonas compartidas gana el orden de 6.1.

**P-TOQ.**
1. Límites, justo debajo, en el valor y encima: 40 de A/B/X/Y, 12 de la cruceta, 0.08 y 1 de las palancas, 200 y 250 ms del doble toque. Con `k` = 1 y 1.144.
2. A, A+B, B al deslizar; el centro del grupo no presiona nada; nunca dos opuestos.
3. Cruceta: las 8 direcciones y sus fronteras; sigue al salirse del borde.
4. Palancas: tocar en el interior no mueve nada; desde cualquier punto de contacto se llega a ±32767 en las 8 direcciones sin salir del área segura.
5. Dos palancas y dos botones a la vez, soltando en cualquier orden. Un segundo dedo en la misma palanca se ignora.
6. L3 y R3 por doble toque y por botón, también con la palanca en movimiento.
7. `CANCEL`, `releaseAll()`, `layout` nuevo y `onConnected`: neutro, y los dedos que siguen apoyados se ignoran hasta levantarlos.
8. Aleatoria con hasta 5 dedos: al levantar todos, el estado es neutro.
9. Sin conexión no se envía nada.

### BUILD (`P-APP`, con el Bluetooth simulado de `QaHidTest`)
1. Panel "Un paso más": aparece si la laptop no está en `padLaptops` o tiene una versión anterior; desaparece si `BOND_BONDED` llega después; sigue en CONNECTING si se cae el enlace; sus dos botones avanzan. Un primer enlace nuevo nunca lo muestra. `BOND_NONE` borra la dirección.
2. Al conectar o recuperar el foco en modo Control no se abre el teclado del teléfono. Al volver a Teclado sí.
3. Cambiar de modo, abrir ⋮, perder el foco y salir: neutro en el reporte 3 y ceros en 1 y 2. El enlace no se corta al cambiar de modo.
4. GIVE_UP y RECOVERED del teclado no sueltan el control. STALLED de cualquiera limpia ambos y reconecta. En modo boot no se envía el reporte 3 ni se reconecta.
5. Volver a vincular desde CONNECTED y CONNECTING desconecta primero.
6. Orientación: horizontal solo en modo Control, con la laptop en `padLaptops` y en STARTING, CONNECTING, UNREACHABLE o CONNECTED. Al volver a la app no gira de STARTING a CONNECTED; con una laptop fuera de la lista nunca gira. Modo, vibración y `padLaptops` se conservan al reabrir.
7. Textos en los dos idiomas, etiquetas en cada control y los mismos 4 permisos.

### DEVICE
Orden recomendado; P-D1 empieza **antes** de volver a vincular.

| ID | Pasos | Se aprueba si | AC |
|---|---|---|---|
| P-D1 | Instalar encima de 1.0.1 y usar el teclado y el trackpad sin tocar nada más. Luego elegir Control y seguir "Un paso más" | Teclado y trackpad funcionan con el enlace anterior. Tras volver a vincular, el control se abre solo y el teclado sigue funcionando | C-9, C-10 |
| P-D2 | En Windows, `Win + R`, `joy.cpl`, Propiedades. Probar cada botón, gatillo, palanca y la cruceta | Cada control mueve solo su eje o botón, y vuelve al centro al soltar | C-11 |
| P-D3 | En Steam, activar la compatibilidad con mandos genéricos, asignar los botones y usar la prueba de mando. Luego jugar 10 minutos | Steam reconoce todos los controles y no hay entradas equivocadas ni perdidas | C-12 |
| P-D4 | 10 minutos con los dos pulgares, incluidos los bordes | Nada se queda presionado, no se activan gestos del sistema y no hay retraso molesto | C-13 |
| P-D5 | Con una palanca y un botón presionados: cambiar a Teclado, bajar las notificaciones y salir de la app | En `joy.cpl` todo vuelve a neutro | C-8 |

El modo control se aprueba cuando pasan C-1 a C-14 y no quedan errores graves abiertos.

## 9. App de prueba Xbox (`DESIGN_XBOX_TEST.md` v1.2)

| ID | Dónde | Prueba | AC |
|---|---|---|---|
| X-MAP | JVM | 283 bytes iguales a 4.2, colecciones balanceadas, entrada de 16 bytes y salida de 8, cada campo en su lugar | X-1 |
| X-REP | JVM | `XboxReport.of`: ejes en ±32767 y 0, gatillos 0 y 1023, hat 0 a 8, cada botón solo, neutro de 4.3 | X-2 |
| X-SCH | JVM | Las pruebas de `PadScheduler` con los dos formatos | X-12, X-7 |
| X-GATE | JVM | Uno en vuelo. Rechazo, estado fallido, 499 y 500 ms. Respuesta tardía y respuesta perdida (termina en `STALLED`). Soltar con un botón presionado y un reporte en vuelo, para éxito, fallo y tiempo agotado. Aleatoria: al soltar todo, lo último confirmado es neutro | X-4 |
| X-GATT | BUILD | Orden, permisos y valores; el mapa leído en trozos de 1, 22 y 512 bytes, `offset` igual al tamaño y mayor; toda petición recibe una sola respuesta | X-3 |
| X-SUB | BUILD | Suscribir, reconectar, `00 00` y `BOND_NONE`; nada sale antes de vincular | X-5 |
| X-OTRO | BUILD | Un reloj conectado antes y otro después: el anuncio sigue y nunca se les llama `connect` ni `cancelConnection` | X-9 |
| X-GIRO | BUILD | Abrir el control, girar y volver: misma actividad y mismo servidor | X-10 |
| X-NOMBRE | BUILD | Nombre demasiado largo: anuncia sin él y lo dice | X-11 |
| X-INF | BUILD | El reporte copiado no tiene direcciones, nombres ni texto | X-6 |
| X-APP | BUILD | La app real pasa todas sus pruebas y su APK no cambia de permisos ni servicios | X-7 |
| X-D | DEVICE | Pasos 2 a 7 de la sección 5; el resultado se clasifica de R1 a R6 | X-8 |
| X-LINK | BUILD | Mantener enlace apagado: nunca se llama a `connect` en un recorrido completo. Encendido: una vez por conexión, después de vincular y con `autoConnect` en true | X-13 |
| X-RESP | BUILD | Una respuesta exacta por petición, también si algo lanza `SecurityException` o `IllegalStateException`; la primera HID se contesta antes de `stopAdvertising` y `connect` | X-14 |
| X-TRAZA | BUILD | Cada petición con su respuesta y en orden; 200 primeros y 100 últimos eventos; sin direcciones ni nombres | X-15 |
| X-LISTO | BUILD | Mostrar control sigue a "lista", y la línea de aviso sobre el control también | X-16 |
