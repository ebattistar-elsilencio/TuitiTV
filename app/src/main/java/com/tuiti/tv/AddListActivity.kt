package com.tuiti.tv

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

class AddListActivity : AppCompatActivity() {
    private val app get() = application as App
    private val store get() = app.store
    private var server: PhoneServer? = null
    private val code = randomCode()

    private lateinit var status: TextView
    private lateinit var done: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_add_list)
        status = findViewById(R.id.status)
        done = findViewById(R.id.done)
        done.setOnClickListener { finish() }
        findViewById<TextView>(R.id.manual).setOnClickListener { askUrl() }
        done.requestFocus()
        if (app.isPhone) { // el QR es para otro celular: acá se escribe la dirección directamente
            findViewById<View>(R.id.qr).visibility = View.GONE
            findViewById<TextView>(R.id.heading).text = "Agregá una lista"
            findViewById<TextView>(R.id.steps).text = "Escribí o pegá la dirección de tu lista .m3u."
            findViewById<TextView>(R.id.manual).text = "Escribir la dirección"
        }
    }

    override fun onStart() {
        super.onStart()
        if (!app.isPhone) startServer()
    }

    override fun onStop() {
        server?.stop()
        server = null
        super.onStop()
    }

    private fun startServer() {
        val steps = findViewById<TextView>(R.id.steps)
        val qr = findViewById<ImageView>(R.id.qr)
        val ip = localIp()
        val page = assets.open("celular.html").bufferedReader().use { it.readText() }
        val started = if (ip == null) null else (8080..8089).firstNotNullOfOrNull { port ->
            try {
                PhoneServer(port, code, page, store, ::show).also { it.start(15_000, true) }
            } catch (e: IOException) {
                null // puerto ocupado
            }
        }
        server = started
        if (started == null) {
            qr.setImageDrawable(null)
            steps.text = "La TV no está conectada a la red.\nConectala al Wi-Fi y volvé a entrar a esta pantalla."
            return
        }
        val base = "http://$ip:${started.listeningPort}"
        // El código va después de # para que no viaje en la dirección.
        qr.setImageBitmap(qrBitmap("$base/#$code"))
        steps.text = "1. Conectá el celular al mismo Wi-Fi que la TV.\n" +
            "2. Escaneá el código con la cámara.\n" +
            "3. Elegí un país o pegá la dirección de tu lista.\n\n" +
            "Sin cámara: entrá a $base\ny escribí el código $code"
    }

    private fun show(message: String) = runOnUiThread {
        status.text = message
        if (store.lists().isNotEmpty()) done.text = "Ver canales"
    }

    private fun askUrl() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText("https://")
            setSelection(text.length)
            // En horizontal el teclado no debe tapar el diálogo, y su tecla ✓ también agrega.
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Dirección de la lista (.m3u)")
            .setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Agregar") { _, _ -> add(input.text.toString()) }
            .show()
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            action == EditorInfo.IME_ACTION_DONE
        }
    }

    private fun add(url: String) {
        show("Descargando la lista…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { store.add("", url) } }
            show(result.fold({ "Lista agregada: ${it.name} (${it.count} canales)" }, { "No se pudo: ${friendly(it)}" }))
        }
    }

    private fun localIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    private fun qrBitmap(text: String): Bitmap {
        val size = 560
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
        val pixels = IntArray(size * size) { if (matrix.get(it % size, it / size)) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    private fun randomCode(): String {
        val letters = "ABCDEFGHJKMNPQRSTUVWXYZ23456789" // sin 0/O ni 1/I/L, que se confunden
        val random = SecureRandom()
        return String(CharArray(6) { letters[random.nextInt(letters.length)] })
    }
}
