package com.landrop.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Executors

class LanHttpServer(
    private val context: Context,
    private val onLog: (String) -> Unit
) {
    @Volatile
    var isRunning = false
        private set

    @Volatile
    var sharedUri: Uri? = null

    @Volatile
    var directOpenMode: Boolean = true

    var port: Int = 8765
        private set

    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    fun start(listenPort: Int) {
        if (isRunning) return
        port = listenPort
        serverSocket = ServerSocket(port)
        isRunning = true
        pool.execute {
            onLog("تم تشغيل الخادم على المنفذ $port")
            while (isRunning) {
                try {
                    val client = serverSocket?.accept() ?: break
                    pool.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (!isRunning) break
                }
            }
        }
    }

    fun stop() {
        isRunning = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        onLog("تم إيقاف المشاركة.")
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 30000
            val remoteIp = s.inetAddress?.hostAddress ?: "unknown"
            val input = s.getInputStream()
            val output = s.getOutputStream()

            val buf = ByteArray(65536)
            var total = 0
            var headerEnd = -1
            while (total < buf.size) {
                val n = input.read(buf, total, buf.size - total)
                if (n <= 0) return
                total += n
                headerEnd = findHeaderEnd(buf, total)
                if (headerEnd >= 0) break
            }
            if (headerEnd < 0) return

            val headerStr = String(buf, 0, headerEnd, Charsets.UTF_8)
            val lines = headerStr.split("\r\n")
            if (lines.isEmpty()) return
            val reqParts = lines[0].split(" ")
            if (reqParts.size < 2) return

            val method = reqParts[0].uppercase()
            val rawTarget = reqParts[1]
            val qIdx = rawTarget.indexOf('?')
            val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
            val query = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""

            val headers = HashMap<String, String>()
            for (i in 1 until lines.size) {
                val c = lines[i].indexOf(':')
                if (c > 0) {
                    headers[lines[i].substring(0, c).trim().lowercase()] =
                        lines[i].substring(c + 1).trim()
                }
            }

            if (method == "POST" && path == "/upload") {
                handleUpload(input, output, headers, query, buf, headerEnd + 4, total, remoteIp)
                return
            }

            if (method != "GET" && method != "HEAD") {
                sendText(output, 405, "Method Not Allowed", "text/plain; charset=utf-8", "Method Not Allowed")
                return
            }

            val headOnly = (method == "HEAD")
            val uri = sharedUri

            when (path) {
                "/portal" -> {
                    onLog("فتح بوابة الويب من $remoteIp")
                    sendPortal(output, uri)
                }
                "/download" -> serveUri(output, uri, headers, forceDownload = true, headOnly = headOnly, remoteIp = remoteIp)
                "/file", "/raw" -> serveUri(output, uri, headers, forceDownload = false, headOnly = headOnly, remoteIp = remoteIp)
                "/", "" -> {
                    if (directOpenMode && uri != null) {
                        serveUri(output, uri, headers, forceDownload = false, headOnly = headOnly, remoteIp = remoteIp)
                    } else {
                        onLog("فتح صفحة المشاركة من $remoteIp")
                        sendPortal(output, uri)
                    }
                }
                else -> sendText(output, 404, "Not Found", "text/plain; charset=utf-8", "Not Found")
            }
        }
    }

    private fun serveUri(
        output: OutputStream,
        uri: Uri?,
        reqHeaders: Map<String, String>,
        forceDownload: Boolean,
        headOnly: Boolean,
        remoteIp: String
    ) {
        if (uri == null) {
            sendPortal(output, null)
            return
        }

        val info = queryFileMeta(uri)
        val totalLen = info.size
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        val dispType = if (forceDownload) "attachment" else "inline"
        val asciiName = info.name.replace(Regex("[^\\x20-\\x7E]|\"|\\\\"), "_").ifBlank { "shared_file" }
        val encodedName = URLEncoder.encode(info.name, "UTF-8").replace("+", "%20")

        var start = 0L
        var end = if (totalLen > 0) totalLen - 1 else 0L
        var isPartial = false

        val rangeHdr = reqHeaders["range"]
        if (totalLen > 0 && rangeHdr != null && rangeHdr.startsWith("bytes=")) {
            val spec = rangeHdr.substring(6).trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val sPart = spec.substring(0, dash).trim()
                val ePart = spec.substring(dash + 1).trim()
                if (sPart.isEmpty()) {
                    val suffix = ePart.toLongOrNull()
                    if (suffix != null) {
                        start = maxOf(0L, totalLen - suffix)
                        end = totalLen - 1
                        isPartial = true
                    }
                } else {
                    val pStart = sPart.toLongOrNull()
                    if (pStart != null) {
                        start = pStart
                        val pEnd = ePart.toLongOrNull()
                        end = if (pEnd != null) minOf(pEnd, totalLen - 1) else totalLen - 1
                        if (start <= end && start < totalLen) isPartial = true
                    }
                }
            }
        }

        val contentLen = if (totalLen > 0) (end - start + 1) else -1L
        val sb = StringBuilder()
        sb.append(if (isPartial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        sb.append("Content-Type: $mime\r\n")
        if (contentLen >= 0) sb.append("Content-Length: $contentLen\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        sb.append("Content-Disposition: $dispType; filename=\"$asciiName\"; filename*=UTF-8''$encodedName\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("Connection: close\r\n")
        if (isPartial && totalLen > 0) sb.append("Content-Range: bytes $start-$end/$totalLen\r\n")
        sb.append("\r\n")

        output.write(sb.toString().toByteArray(Charsets.UTF_8))

        if (!isPartial || start == 0L) {
            onLog("${if (forceDownload) "تنزيل" else "فتح"} ${info.name} ← $remoteIp")
        }

        if (headOnly || contentLen == 0L) {
            output.flush()
            return
        }

        context.contentResolver.openInputStream(uri)?.use { stream ->
            skipExact(stream, start)
            val copyBuf = ByteArray(65536)
            var remaining = if (contentLen >= 0) contentLen else Long.MAX_VALUE
            while (remaining > 0 && isRunning) {
                val toRead = minOf(copyBuf.size.toLong(), remaining).toInt()
                val n = stream.read(copyBuf, 0, toRead)
                if (n <= 0) break
                output.write(copyBuf, 0, n)
                if (contentLen >= 0) remaining -= n
            }
        }
        output.flush()
    }

    private fun handleUpload(
        input: InputStream,
        output: OutputStream,
        headers: Map<String, String>,
        query: String,
        initialBuf: ByteArray,
        bodyStart: Int,
        totalRead: Int,
        remoteIp: String
    ) {
        val contentLength = headers["content-length"]?.toLongOrNull() ?: 0L
        if (contentLength <= 0) {
            sendText(output, 400, "Bad Request", "application/json; charset=utf-8", """{"ok":false}""")
            return
        }

        val rawName = headers["x-file-name"]?.let { URLDecoder.decode(it, "UTF-8") }
            ?: getQueryParam(query, "filename")
            ?: "pc_upload_${System.currentTimeMillis()}.bin"
        val safeName = File(rawName).name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "file.bin" }

        var written = 0L
        openReceivedOutputStream(safeName).use { dest ->
            val already = maxOf(0, totalRead - bodyStart)
            if (already > 0) {
                val toWrite = minOf(already.toLong(), contentLength).toInt()
                dest.write(initialBuf, bodyStart, toWrite)
                written += toWrite
            }
            val buf = ByteArray(65536)
            while (written < contentLength && isRunning) {
                val toRead = minOf(buf.size.toLong(), contentLength - written).toInt()
                val n = input.read(buf, 0, toRead)
                if (n <= 0) break
                dest.write(buf, 0, n)
                written += n
            }
        }

        onLog("تم استلام ملف من ($remoteIp): $safeName")
        val escaped = safeName.replace("\"", "\\\"")
        sendText(output, 200, "OK", "application/json; charset=utf-8", """{"ok":true,"filename":"$escaped"}""")
    }

    private fun openReceivedOutputStream(fileName: String): OutputStream {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/LanDrop")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                return context.contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Cannot open MediaStore stream")
            }
        }
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "LanDrop")
        dir.mkdirs()
        return FileOutputStream(File(dir, fileName))
    }

    private fun sendPortal(output: OutputStream, uri: Uri?) {
        val meta = uri?.let { queryFileMeta(it) }
        val card = if (meta != null) {
            """
            <div class='card'>
              <div class='badge'>ملف متاح من الهاتف</div>
              <h2>${escapeHtml(meta.name)}</h2>
              <div class='actions'>
                <a class='btn primary' href='/file' target='_blank'>فتح الملف مباشرة</a>
                <a class='btn secondary' href='/download'>تنزيل</a>
              </div>
            </div>
            """.trimIndent()
        } else {
            "<div class='card'><p>لا يوجد ملف مشارك حالياً من الهاتف.</p></div>"
        }

        val html = """
            <!DOCTYPE html><html lang='ar' dir='rtl'><head>
            <meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>
            <title>LanDrop Mobile</title>
            <style>
            body{margin:0;font-family:system-ui,sans-serif;background:#0f172a;color:#f8fafc;padding:20px;}
            .wrap{max-width:480px;margin:0 auto;}
            h1{color:#34d399;margin:0 0 12px;}
            .card{background:#1e293b;border:1px solid #334155;border-radius:16px;padding:18px;margin-bottom:16px;}
            .badge{display:inline-block;background:rgba(16,185,129,.2);color:#34d399;padding:4px 10px;border-radius:999px;font-size:.8rem;margin-bottom:8px;}
            .actions{display:flex;gap:10px;margin-top:12px;}
            .btn{flex:1;text-align:center;text-decoration:none;padding:12px;border-radius:12px;font-weight:700;border:none;cursor:pointer;}
            .primary{background:#10b981;color:#052e16;}
            .secondary{background:#334155;color:#f8fafc;}
            input[type=file]{width:100%;margin-bottom:10px;}
            </style></head><body><div class='wrap'>
            <h1>LanDrop</h1>
            $card
            <div class='card'>
              <div class='badge'>إرسال ملف إلى الهاتف</div>
              <input type='file' id='f'>
              <button class='btn primary' style='width:100%' onclick='up()'>إرسال للهاتف</button>
              <div id='st' style='margin-top:10px;color:#34d399'></div>
            </div></div>
            <script>
            async function up(){
              const i=document.getElementById('f'),s=document.getElementById('st');
              if(!i.files||!i.files[0])return;
              const f=i.files[0]; s.textContent='جاري الإرسال...';
              const r=await fetch('/upload?filename='+encodeURIComponent(f.name),{method:'POST',headers:{'X-File-Name':encodeURIComponent(f.name)},body:f});
              const j=await r.json(); s.textContent=j.ok?'تم الإرسال: '+j.filename:'فشل';
            }
            </script></body></html>
        """.trimIndent()
        sendText(output, 200, "OK", "text/html; charset=utf-8", html)
    }

    private fun sendText(output: OutputStream, code: Int, reason: String, type: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val hdr = "HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        output.write(hdr.toByteArray(Charsets.UTF_8))
        output.write(bytes)
        output.flush()
    }

    data class FileMeta(val name: String, val size: Long)

    fun queryFileMeta(uri: Uri): FileMeta {
        var name = "shared_file"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = c.getString(nameIdx) ?: name
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
            }
        }
        return FileMeta(name, size)
    }

    private fun skipExact(stream: InputStream, bytesToSkip: Long) {
        var rem = bytesToSkip
        val tmp = ByteArray(8192)
        while (rem > 0) {
            val skipped = stream.skip(rem)
            if (skipped > 0) {
                rem -= skipped
            } else {
                val n = stream.read(tmp, 0, minOf(tmp.size.toLong(), rem).toInt())
                if (n <= 0) break
                rem -= n
            }
        }
    }

    private fun findHeaderEnd(buf: ByteArray, len: Int): Int {
        for (i in 0..len - 4) {
            if (buf[i] == 13.toByte() && buf[i + 1] == 10.toByte() &&
                buf[i + 2] == 13.toByte() && buf[i + 3] == 10.toByte()
            ) return i
        }
        return -1
    }

    private fun getQueryParam(query: String, key: String): String? {
        for (part in query.split("&")) {
            val eq = part.indexOf('=')
            if (eq > 0 && part.substring(0, eq) == key) {
                return URLDecoder.decode(part.substring(eq + 1), "UTF-8")
            }
        }
        return null
    }

    private fun escapeHtml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
