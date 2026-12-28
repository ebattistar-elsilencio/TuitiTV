# Tuiti TV

App de IPTV para Google TV / Android TV. No trae canales: las listas `.m3u` se agregan
escaneando un QR con el celular, y quedan guardadas en la TV.

## Uso
- **Agregar una lista:** "+ Agregar lista", escanear el QR (celular y TV en el mismo Wi-Fi) y elegir una de iptv-org o pegar una dirección.
- **Actualización:** al abrir la app, si la lista activa tiene más de un día. Si falla, sigue la última copia.
- **Cámaras en vivo:** en el menú de listas, "+ Agregar “Cámaras en vivo”". Son cámaras de Argentina por zona y se abren en la app de YouTube. La lista es `camaras.m3u`, en este repositorio: se corrige ahí y llega a la TV sin reinstalar.
- **Favoritos:** mantener OK sobre un canal y elegir "Agregar a favoritos", o mantener OK mientras se lo mira.
- **Grupos propios:** mantener OK sobre un canal para sumarlo a un grupo nuevo o existente. Sirven con todas las listas.
- **Ordenar grupos:** mantener OK sobre un grupo para moverlo, cambiarle el nombre u ocultarlo. Vale solo para esa lista y se conserva al actualizarla. Los canales de un grupo oculto siguen en "Todos" y en la búsqueda.
- **Reproductor:** ▲▼ o CH+/CH- cambian de canal. Si uno no responde, salta al siguiente.
- **Pausa y retroceso:** OK pausa y ◀ ▶ saltan 10 segundos. En vivo se retrocede al menos el último minuto visto, y más si el servidor lo permite; la pausa aguanta unos minutos, según la calidad del canal. Los videos grabados siguen donde se dejaron.

- **En el celular:** tocar el video muestra los botones de pausa, 10 segundos, canal y favorito. Las listas se agregan escribiendo la dirección.

## Compilar
Con JDK 17, Android SDK 34 y Gradle 8.2: `gradle testDebugUnitTest assembleDebug`.
También lo compila GitHub Actions y deja el APK como artefacto.

## Instalar en la TV
Activar la depuración en las opciones de desarrollador y:

    adb connect IP_DE_LA_TV
    adb install -r app/build/outputs/apk/debug/app-debug.apk
