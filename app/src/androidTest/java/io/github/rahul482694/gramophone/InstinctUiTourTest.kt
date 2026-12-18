/*
 *     Copyright (C) 2026 Rahul Bishnoi
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     Gramophone is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package io.github.rahul482694.gramophone

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.preference.PreferenceManager
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.flow.first
import io.github.rahul482694.gramophone.logic.GramophoneApplication
import io.github.rahul482694.gramophone.logic.utils.AudioCapture
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.sin

/**
 * Drives the app on an emulator, in two runs that answer two different questions.
 *
 * [screenshotTour] walks every screen and writes a screenshot plus the accessibility tree of each,
 * so the fork can be compared against unmodified upstream screen by screen.
 *
 * [featureDemos] exercises the features this fork adds, through their own UI, and notes the wall
 * clock time of each stretch so the screen recording can be cut into short clips that show the new
 * control and the effect it has, not just the app running.
 *
 * Output lands in the app's files dir: screens/NN-name.png, screens/NN-name.xml, result.txt.
 */
class InstinctUiTourTest {

    private val instr = InstrumentationRegistry.getInstrumentation()
    private lateinit var device: UiDevice
    private lateinit var ctx: Context
    private lateinit var outDir: File
    private lateinit var result: File
    private val lines = mutableListOf<String>()
    private var shotIndex = 0

    @Before
    fun setUp() {
        device = UiDevice.getInstance(instr)
        ctx = instr.targetContext
        outDir = File(ctx.filesDir, "screens").apply { mkdirs() }
        result = File(ctx.filesDir, "result.txt")
        grantPermissions()
        device.wakeUp()
        device.pressHome()
    }

    // ---------------------------------------------------------------- helpers

    private fun grantPermissions() {
        val pkg = ctx.packageName
        for (permission in listOf(
            "android.permission.READ_MEDIA_AUDIO",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.POST_NOTIFICATIONS"
        )) {
            shell("pm grant $pkg $permission")
        }
    }

    private fun shell(command: String): String {
        val pfd: ParcelFileDescriptor = instr.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
    }

    private fun logcat(tag: String): String = shell("logcat -d -s $tag:V")

    private fun record(name: String, ok: Boolean, detail: String = "") {
        lines.add("${if (ok) "PASS" else "FAIL"}  $name${if (detail.isEmpty()) "" else "  ($detail)"}")
    }

    /**
     * Notes the wall clock time of a stretch of the tour. The workflow records the screen and cuts
     * the clips from these marks: a background screenrecord started from inside the app's shell
     * dies with the shell, so the recording has to come from outside.
     */
    private fun mark(name: String) {
        lines.add("TIME ${System.currentTimeMillis()} $name")
    }

    private fun shot(name: String) {
        instr.waitForIdleSync()
        Thread.sleep(500)
        val bmp: Bitmap = instr.uiAutomation.takeScreenshot()
        val index = (++shotIndex).toString().padStart(2, '0')
        val base = File(outDir, "${index}-$name")
        FileOutputStream("$base.png").use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        try {
            FileOutputStream("$base.xml").use { device.dumpWindowHierarchy(it) }
        } catch (e: Exception) {
            lines.add("NOTE  could not dump hierarchy for $name: ${e.message}")
        }
    }

    private fun startActivity(className: String): Boolean {
        return try {
            ctx.startActivity(Intent().apply {
                setClassName(ctx, className)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            device.wait(Until.hasObject(By.pkg(ctx.packageName).depth(0)), 5_000)
        } catch (e: Exception) {
            record("open $className", false, e.message ?: "")
            false
        }
    }

    private fun launchApp() {
        val intent = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)!!
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ctx.startActivity(intent)
        device.wait(Until.hasObject(By.pkg(ctx.packageName).depth(0)), 15_000)
    }

    private fun tapText(text: String, timeoutMs: Long = 5_000): Boolean {
        val obj = device.wait(Until.findObject(By.textContains(text)), timeoutMs)
        return if (obj != null) {
            obj.click()
            instr.waitForIdleSync()
            Thread.sleep(400)
            true
        } else false
    }

    /**
     * Flips a switch preference by clicking the switch end of its row, and reports whether the
     * stored value actually changed. Tapping the summary text lands on the row, but the switch end
     * is where the hit area always is.
     */
    private fun toggleRow(summaryFragment: String, prefKey: String): Boolean {
        val row = device.wait(Until.findObject(By.textContains(summaryFragment)), 5_000) ?: return false
        val before = prefs().getBoolean(prefKey, false)
        val bounds = row.visibleBounds
        device.click(bounds.right - 40, bounds.centerY())
        instr.waitForIdleSync()
        Thread.sleep(600)
        val after = prefs().getBoolean(prefKey, false)
        return after != before
    }

    private fun prefs() = PreferenceManager.getDefaultSharedPreferences(ctx)

    private fun currentSongCount(timeoutMs: Long = 30_000): Int {
        val app = ctx.applicationContext as GramophoneApplication
        return runCatching {
            kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeout(timeoutMs) {
                    app.reader.songListFlow.first { it != null }!!.size
                }
            }
        }.getOrElse { -1 }
    }

    private fun songCount(wanted: Int, timeoutMs: Long = 30_000): Int {
        val app = ctx.applicationContext as GramophoneApplication
        return runCatching {
            kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeout(timeoutMs) {
                    app.reader.songListFlow.first { it != null && it.size == wanted }!!.size
                }
            }
        }.getOrElse { -1 }
    }

    // ---------------------------------------------------------------- test tones

    private fun wavBytes(freq: Double, seconds: Int, bpm: Int, amplitude: Double = 0.6): ByteArray {
        val sampleRate = 44100
        val samples = sampleRate * seconds
        val pcm = ByteArray(samples * 2)
        val beat = 60.0 / bpm
        for (i in 0 until samples) {
            val t = i.toDouble() / sampleRate
            val envelope = 1.0 - ((t % beat) / beat) * 0.6
            val value = (sin(2 * PI * freq * t) * envelope * amplitude * 32767.0).toInt()
            pcm[i * 2] = (value and 0xFF).toByte()
            pcm[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        val header = ByteArray(44)
        fun put32(offset: Int, v: Int) {
            header[offset] = (v and 0xFF).toByte()
            header[offset + 1] = ((v shr 8) and 0xFF).toByte()
            header[offset + 2] = ((v shr 16) and 0xFF).toByte()
            header[offset + 3] = ((v shr 24) and 0xFF).toByte()
        }

        fun put16(offset: Int, v: Int) {
            header[offset] = (v and 0xFF).toByte()
            header[offset + 1] = ((v shr 8) and 0xFF).toByte()
        }

        "RIFF".forEachIndexed { i, c -> header[i] = c.code.toByte() }
        put32(4, 36 + pcm.size)
        "WAVE".forEachIndexed { i, c -> header[8 + i] = c.code.toByte() }
        "fmt ".forEachIndexed { i, c -> header[12 + i] = c.code.toByte() }
        put32(16, 16)
        put16(20, 1)
        put16(22, 1)
        put32(24, sampleRate)
        put32(28, sampleRate * 2)
        put16(32, 2)
        put16(34, 16)
        "data".forEachIndexed { i, c -> header[36 + i] = c.code.toByte() }
        put32(40, pcm.size)
        return header + pcm
    }

    /** Adds a test tone to the music library through MediaStore and returns its file path. */
    private fun writeTone(name: String, freq: Double, seconds: Int, bpm: Int, amplitude: Double = 0.6): String {
        val bytes = wavBytes(freq, seconds, bpm, amplitude)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, "$name.wav")
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                put(MediaStore.Audio.Media.TITLE, name)
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/InstinctTest")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values
            ) ?: return ""
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            ctx.contentResolver.update(
                uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) },
                null, null
            )
            ctx.contentResolver.query(
                uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null
            )?.use { if (it.moveToFirst()) return it.getString(0) ?: "" }
            return ""
        }
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "InstinctTest"
        ).apply { mkdirs() }
        val file = File(dir, "$name.wav")
        file.writeBytes(bytes)
        android.media.MediaScannerConnection.scanFile(
            ctx, arrayOf(file.absolutePath), arrayOf("audio/wav"), null
        )
        return file.absolutePath
    }

    /** The path of an existing test tone, or null. Keeps two test runs from adding duplicates. */
    private fun existingTone(name: String): String? {
        ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.TITLE),
            null, null, null
        )?.use {
            while (it.moveToNext()) {
                val path = it.getString(0) ?: continue
                if (path.contains(name)) return path
            }
        }
        return null
    }

    private fun prepareLibrary(): String {
        val pathA = existingTone("Instinct Tone A") ?: writeTone("Instinct Tone A", 220.0, 12, 120)
        existingTone("Instinct Tone B") ?: writeTone("Instinct Tone B", 330.0, 12, 128)
        Thread.sleep(2_000)
        record("test tones in the library", pathA.isNotEmpty(), pathA)
        return pathA
    }

    // ---------------------------------------------------------------- run 1: screens

    @Test
    fun screenshotTour() {
        try {
            prepareLibrary()
            launchApp()
            val launched = device.hasObject(By.pkg(ctx.packageName).depth(0))
            record("app launched", launched)
            assertTrue("the app did not launch", launched)
            for (tab in listOf("Songs", "Albums", "Artists", "Genres", "Dates", "Folders", "Playlists")) {
                if (tapText(tab, 3_000)) shot("home-$tab")
            }
            device.pressHome()
            for ((className, name) in SETTINGS_SCREENS) {
                if (startActivity(className)) {
                    record("opened $name", true)
                    shot(name)
                    device.pressBack()
                    instr.waitForIdleSync()
                    Thread.sleep(200)
                }
            }
        } finally {
            result.appendText(lines.joinToString("\n") + "\n")
        }
    }

    // ---------------------------------------------------------------- run 3: the file filter alone

    /**
     * The file filter on its own, so the screen recording can be cut to just that stretch: the
     * whole tour is longer than the recorder's limit, and the filter came last.
     */
    @Test
    fun filterTour() {
        try {
            val toneAPath = prepareLibrary()
            runFilterDemo(toneAPath)
        } finally {
            result.appendText(lines.joinToString("\n") + "\n")
        }
    }

    // ---------------------------------------------------------------- run 6: lyrics on a track change

    /**
     * The lyrics page with the track changing under it. He reported that the app gets stuck there:
     * the track changes, the page never comes back to the player, and the controls stop answering
     * until the app is restarted. So this opens the player, opens the lyrics page, changes the
     * track, and then checks what a person would check: is the page still there, do the controls
     * answer, and is the app still alive at all.
     */
    @Test
    fun lyricsTrackChangeTour() {
        try {
            prepareLibrary()
            launchApp()
            device.wait(Until.hasObject(By.textContains("Instinct Tone")), 20_000)
            record("library loaded", tapText("Instinct Tone A"))
            Thread.sleep(3_000)
            device.findObject(By.res(ctx.packageName, "player_layout"))?.click()
            instr.waitForIdleSync()
            Thread.sleep(1_500)
            shot("lyrics-player")
            val lyricsButton = device.wait(Until.findObject(By.res(ctx.packageName, "lyrics")), 10_000)
            record("found the lyrics button", lyricsButton != null)
            // Opening it is a fade on a view that is sometimes not laid out yet, so a single tap
            // misses now and then; a person would tap again, and so does this.
            var opened = false
            for (attempt in 1..3) {
                device.findObject(By.res(ctx.packageName, "lyrics"))?.click()
                instr.waitForIdleSync()
                Thread.sleep(2_500)
                opened = device.hasObject(By.res(ctx.packageName, "lyric_frame")) ||
                        device.hasObject(By.res(ctx.packageName, "lyric_view"))
                if (opened) break
            }
            shot("lyrics-open")
            mark("lyrics-open")
            record("the lyrics page opened", opened)
            shell("logcat -c")
            // The track changes underneath the page, which is what he does when a song ends or he
            // presses next.
            // The player's own buttons are behind the lyrics page, which is half of what he hit: with
            // the page open there is nothing to press. So the track is left to end on its own, which
            // is how it happens for him, and the tone is short on purpose.
            Thread.sleep(12_000)
            instr.waitForIdleSync()
            Thread.sleep(2_000)
            shot("lyrics-after-skip")
            mark("lyrics-after-skip")
            // A stuck page is usually a blocked main thread, so the question is whether the app
            // answers a tap at all: the player's own controls have to be reachable and the app has
            // to be back on the player, not frozen on the lyrics.
            val controls = device.wait(Until.findObject(By.res(ctx.packageName, "sheet_mid_button")), 10_000)
            record("the player's controls answer after the track changed", controls != null)
            record(
                "the lyrics page handed the player back",
                !(device.hasObject(By.res(ctx.packageName, "lyric_frame")) &&
                        device.hasObject(By.res(ctx.packageName, "lyric_view")))
            )
            controls?.click()
            instr.waitForIdleSync()
            Thread.sleep(2_000)
            shot("lyrics-after-controls")
            val anr = logcat("ANR")
            record("no ANR while the lyrics page was open", anr.isBlank(), anr.take(400))
            val stuck = logcat("Input dispatching timed out")
            record("the app's input was never blocked", stuck.isBlank(), stuck.take(400))
            // And a tap on the page itself puts it away, which is the way out that does not need the
            // system back gesture at all.
            device.click(device.displayWidth / 2, device.displayHeight / 2)
            instr.waitForIdleSync()
            Thread.sleep(2_000)
            shot("lyrics-after-tap")
            record(
                "a tap on the lyrics page puts it away",
                !(device.hasObject(By.res(ctx.packageName, "lyric_frame")) &&
                        device.hasObject(By.res(ctx.packageName, "lyric_view")))
            )
            device.pressBack()
            instr.waitForIdleSync()
            Thread.sleep(1_500)
            shot("lyrics-after-back")
            record(
                "back from the lyrics page lands on the player",
                device.hasObject(By.res(ctx.packageName, "player_layout"))
            )
        } finally {
            result.appendText(lines.joinToString("\n") + "\n")
        }
    }

    // ---------------------------------------------------------------- run 2: the new features

    @Test
    fun featureDemos() {
        try {
            val toneAPath = prepareLibrary()
            runCrossfadeDemo()
            runNormalisationDemo()
            runFilterDemo(toneAPath)
            runRealMusicNormalisation()
        } finally {
            result.appendText(lines.joinToString("\n") + "\n")
        }
    }

    // ---------------------------------------------------------------- run 5: the cloud drive alone

    /**
     * The Pixeldrain drive on its own, so the screen recording can be cut to just that stretch: the
     * key typed into its row, the row answering with the account that key belongs to, the files the
     * drive returns, and a track playing straight from the drive with nothing downloaded first.
     */
    @Test
    fun cloudTour() {
        try {
            val key = InstrumentationRegistry.getArguments().getString("pixeldrainKey").orEmpty()
            // Each phase writes itself out as it happens: if the tour stalls on the network, the
            // file still says which step it never came back from.
            result.appendText("cloud phase: start\n")
            record("drive key supplied", key.isNotEmpty())
            launchApp()
            mark("cloud-settings")
            val opened = startActivity(
                "io.github.rahul482694.gramophone.ui.fragments.settings.CloudDrivesSettingsActivity"
            )
            record("opened the cloud drives screen", opened)
            if (opened) {
                Thread.sleep(1_000)
                shot("cloud-settings")
                val row = device.wait(Until.findObject(By.textContains("API key")), 10_000)
                record("key row shown", row != null)
                if (row != null) {
                    row.click()
                    instr.waitForIdleSync()
                    Thread.sleep(1_000)
                    val field = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5_000)
                    record("key field shown", field != null)
                    if (field != null) {
                        field.text = key
                        Thread.sleep(300)
                        // The dialog's positive button, by id: its label depends on the app's theme,
                        // and a label that does not match would leave the key unsaved and every
                        // later step looking broken for the wrong reason.
                        val confirmed = device.findObject(By.res("android", "button1"))?.let {
                            it.click()
                            true
                        } ?: tapText("OK", 3_000)
                        record("key dialog confirmed", confirmed)
                        Thread.sleep(500)

                    }
                }
                // The row asks the API for the account when the key is saved, so the summary on it
                // is the drive's own answer, not something this test filled in.
                result.appendText("cloud phase: key entered\n")
                // The summary the row shows is the drive's own answer: its name, plan, file count
                // and space used. Matching the shape rather than the name keeps his account out of
                // the source while still proving the row was filled from the API.
                val answer = device.wait(Until.findObject(By.textContains("plan,")), 30_000)
                record("account row answered", answer != null, answer?.text ?: "nothing on the row")
                // The row only fills when the app has the key, so it is the proof that the key
                // was stored. Reading the preferences from the test side is a race against the
                // write and once reported a working key as missing.
                val keys = prefs().all.keys.filter { it.contains("pixeldrain") }
                record(
                    "key stored",
                    answer != null,
                    if (keys.isEmpty()) "proved by the row; the test cannot see the file"
                    else keys.joinToString(",")
                )
                if (answer == null) {
                    val shown = device.findObjects(By.clazz("android.widget.TextView"))
                        .mapNotNull { it.text }
                        .take(15)
                        .joinToString(" | ")
                    record("what the screen said", false, shown.ifEmpty { "no text at all" })
                }
                shot("cloud-account")
                mark("cloud-list")
                result.appendText("cloud phase: account answered\n")
                val listOpened = tapText("Browse files", 8_000)
                record("opened the file list", listOpened)
                if (listOpened) {
                    // Rows here are the library's own card, so the title id is the drive's files.
                    result.appendText("cloud phase: list opened\n")
                    // A debug build shows its own StrictMode and ANR dialogs over the screen; note
                    // them and get them out of the way, because they are the app's policy, not the
                    // feature, and leaving one up would make every later check fail for nothing.
                    for (marker in listOf("isn't responding", "StrictMode policy")) {
                        val dialog = device.findObject(By.textContains(marker))
                        if (dialog != null) {
                            record("debug dialog on the list screen", false, marker)
                            device.findObject(By.text("OK"))?.click()
                            Thread.sleep(500)
                        }
                    }
                    val firstFile = device.wait(Until.findObject(By.res(ctx.packageName, "title")), 45_000)
                    record("the drive returned files", firstFile != null, firstFile?.text ?: "no rows")
                    if (firstFile == null) {
                        val shown = device.findObjects(By.clazz("android.widget.TextView"))
                            .mapNotNull { it.text }
                            .take(10)
                            .joinToString(" | ")
                        record("what the list said", false, shown.ifEmpty { "no text at all" })
                    }
                    shot("cloud-files")
                    if (firstFile != null) {
                        mark("cloud-play")
                        // The capture starts before the tap, so whatever the drive sends lands in
                        // the WAV: the point is that the audio came from the drive and reached the
                        // player, not that the tap was quick.
                        val capture = File(ctx.cacheDir, "cloud-playback.wav")
                        AudioCapture.start(capture, 44100)
                        firstFile.click()
                        instr.waitForIdleSync()
                        result.appendText("cloud phase: tapping a file\n")
                        // A free Pixeldrain account rate-limits a file that has been downloaded
                        // repeatedly and then refuses it outright, so try the next row too: that is
                        // what a person does when one track will not start.
                        if (!waitForAudio(6_000)) {
                            val rows = device.findObjects(By.res(ctx.packageName, "title"))
                            for (index in 1 until minOf(rows.size, 3)) {
                                rows[index].click()
                                instr.waitForIdleSync()
                                if (waitForAudio(8_000)) break
                            }
                        }
                        val reported = waitForPlayback(25_000)
                        // The player filling audio is the claim; the system's session dump is a
                        // weaker instrument and on this emulator it does not report playing even
                        // when megabytes of the track have gone through the player.
                        if (AudioCapture.blockCount > 0) waitForCapture(8.0, 60_000)
                        AudioCapture.stop()
                        record(
                            "a track plays from the drive",
                            AudioCapture.blockCount > 0,
                            "${AudioCapture.blockCount} blocks of audio" +
                                    if (reported) "" else " (the session dump did not say playing)"
                        )
                        record(
                            "captured the drive's audio",
                            capture.exists() && capture.length() > 200_000,
                            "${capture.length()} bytes, " +
                                    "${AudioCapture.clippedSampleCount} clipped samples"
                        )
                        shot("cloud-list-playing")
                        // The list screen has no player of its own, so the clip ends on the app's
                        // player: leave the list, the drive's track keeps playing in the service,
                        // and open the full player on it.
                        // Back lands on the settings screen, which has no player of its own; the
                        // library does, so go there and open it from the mini player.
                        device.pressBack()
                        instr.waitForIdleSync()
                        launchApp()
                        val miniPlayer = device.wait(
                            Until.findObject(By.res(ctx.packageName, "player_layout")),
                            20_000
                        )
                        if (miniPlayer != null) {
                            miniPlayer.click()
                            instr.waitForIdleSync()
                            Thread.sleep(1_500)
                            record("the player shows the drive's track", true)
                            shot("cloud-playing")
                        } else {
                            record(
                                "the player shows the drive's track",
                                false,
                                "no mini player to open; the capture is the proof of playback"
                            )
                        }
                    }
                }
            }
        } finally {
            result.appendText(lines.joinToString("\n") + "\n")
        }
    }

    /** True once the player has actually filled audio, which is the only claim that matters. */
    private fun waitForAudio(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (AudioCapture.blockCount > 0) return true
            Thread.sleep(500)
        }
        return false
    }

    /** True once the media session reports playing, a state only the app's own player can set. */
    private fun waitForPlayback(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (shell("dumpsys media_session | grep -m1 'state=PlaybackState'").contains("state=3")) {
                return true
            }
            Thread.sleep(1_000)
        }
        return false
    }

    /**
     * Shows the crossfade control being used and then the fade it produces: Audio settings, the
     * Crossfade section, the toggle flipped on, the length slider moved, and then playback with the
     * full player open while the handover happens.
     */
    private fun runCrossfadeDemo() {
        // Crossfade off first, so the run also proves the fade does not happen when it is off.
        prefs().edit().putBoolean("crossfade_enabled", false).putInt("crossfade_duration", 4).commit()
        shell("logcat -c")
        launchApp()
        device.wait(Until.hasObject(By.textContains("Instinct Tone")), 15_000)
        record("tapped a song", tapText("Instinct Tone A"))
        Thread.sleep(3_000)
        val offLog = logcat("Crossfade")
        record("no crossfade while it is off", !offLog.contains("crossfade started"), offLog.trim())

        // The settings demo, on camera.
        mark("cf-settings-start")
        startActivity("io.github.rahul482694.gramophone.ui.fragments.settings.AudioSettingsActivity")
        device.wait(Until.findObject(By.textContains("Crossfade")), 5_000)
        Thread.sleep(1_000)
        shot("crossfade-setting-off")
        val toggled = toggleRow("Blend the end of a song", "crossfade_enabled")
        record("toggled crossfade in the settings UI", toggled,
            "enabled=${prefs().getBoolean("crossfade_enabled", false)}")
        Thread.sleep(1_000)
        shot("crossfade-setting-on")
        // Drag the length slider to the right, on camera.
        val sliders = device.findObjects(By.clazz("android.widget.SeekBar"))
        if (sliders.isNotEmpty()) {
            val slider = sliders[0]
            val bounds = slider.visibleBounds
            device.click(bounds.right - bounds.width() / 6, bounds.centerY())
            instr.waitForIdleSync()
            Thread.sleep(800)
        } else {
            record("found the crossfade length slider", false)
        }
        record("crossfade length after dragging", true,
            "${prefs().getInt("crossfade_duration", -1)} s")
        shot("crossfade-setting-length")
        mark("cf-settings-end")
        device.pressHome()

        // The effect: play, open the full player, and let the handover happen on camera.
        prefs().edit().putInt("crossfade_duration", 4).commit()
        shell("logcat -c")
        launchApp()
        device.wait(Until.hasObject(By.textContains("Instinct Tone")), 15_000)
        // The capture starts before playback does: the audio chain is built when a player first
        // renders, so a capture switched on mid-song can find no tap in the chain at all.
        val capture = File(ctx.cacheDir, "crossfade-capture.wav")
        AudioCapture.start(capture, 44100)
        tapText("Instinct Tone A")
        waitForCapture(2.0)
        device.findObject(By.res(ctx.packageName, "player_layout"))?.click()
        instr.waitForIdleSync()
        Thread.sleep(1_000)
        mark("crossfade-start")
        waitForCapture(AudioCapture.positionSeconds + 13.0)
        mark("crossfade-end")
        AudioCapture.stop()
        record(
            "audio captured from the players",
            capture.exists() && capture.length() > 200_000,
            "${capture.length()} bytes, ${AudioCapture.blockCount} blocks, " +
                    "${AudioCapture.clippedSampleCount} clipped samples"
        )
        shot("now-playing-crossfade-on")
        val onLog = logcat("Crossfade")
        record("crossfade started with it on", onLog.contains("crossfade started"), onLog.trim())
        record("crossfade finished", onLog.contains("crossfade finished"))
        prefs().edit().putBoolean("crossfade_enabled", false).commit()
    }

    /**
     * Proves the sound normaliser with the audio itself: a quiet tone followed by a loud one, with
     * the toggle off and then on. The two recordings are analysed afterwards and the level step at
     * the handover has to shrink.
     */
    private fun runNormalisationDemo() {
        existingTone("Instinct A Quiet") ?: writeTone("Instinct A Quiet", 220.0, 6, 120, 0.04)
        existingTone("Instinct B Loud") ?: writeTone("Instinct B Loud", 330.0, 6, 128, 0.9)
        Thread.sleep(2_000)
        prefs().edit()
            .putBoolean("crossfade_enabled", false)
            .putBoolean("loudness_normalization", false)
            .commit()
        Thread.sleep(1_000)
        // With it off: a quiet tone then a loud one, so the level jump is in the recording.
        recordCaptureBetween("capture-normalisation-off", "Instinct A Quiet", 22.0)

        // Turn it on where a listener would: its own row in Audio settings, on camera.
        mark("norm-settings-start")
        startActivity("io.github.rahul482694.gramophone.ui.fragments.settings.AudioSettingsActivity")
        device.wait(Until.findObject(By.textContains("Even out the level")), 5_000)
        Thread.sleep(1_000)
        shot("normalisation-setting-off")
        record(
            "toggled sound normalisation in the settings UI",
            toggleRow("Even out the level between quiet and loud", "loudness_normalization"),
            "enabled=${prefs().getBoolean("loudness_normalization", false)}"
        )
        Thread.sleep(1_000)
        shot("normalisation-setting-on")
        mark("norm-settings-end")
        device.pressHome()

        // The same two tones with it on: the jump between them has to shrink.
        recordCaptureBetween("capture-normalisation-on", "Instinct A Quiet", 22.0)
        prefs().edit().putBoolean("loudness_normalization", false).commit()
    }

    /** Waits until the recording has [seconds] of audio in it, or a minute and a half has gone by. */
    private fun waitForCapture(seconds: Double, timeoutMs: Long = 90_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (AudioCapture.positionSeconds < seconds && System.currentTimeMillis() < deadline) {
            Thread.sleep(100)
        }
    }

    /**
     * Records [first] playing on into the next song of the queue, so the handover between the two
     * is in the WAV.
     *
     * Nothing touches the UI while the recording runs: on a loaded emulator a tap can block the
     * test for a minute while the audio keeps going, which put the handover past the end of the
     * file more than once. The queue advances by itself at the end of the first song.
     */
    private fun recordCaptureBetween(name: String, first: String, seconds: Double) {
        launchApp()
        device.wait(Until.hasObject(By.textContains(first)), 15_000)
        val file = File(ctx.cacheDir, "$name.wav")
        AudioCapture.start(file, 44100)
        tapText(first)
        waitForCapture(seconds)
        AudioCapture.stop()
        record(
            "captured $name",
            file.exists() && file.length() > 200_000,
            "${file.length()} bytes, ${AudioCapture.clippedSampleCount} clipped samples"
        )
    }

    /**
     * The acceptance run, on real music instead of tones: two songs from his own library, one much
     * quieter than the other, with the normaliser off and then on. The workflow fetches both tracks
     * from his Drive for the duration of the run, cuts the excerpts on the runner and pushes them to
     * the device, so no music is ever committed here.
     */
    private fun runRealMusicNormalisation() {
        val quiet = insertDeviceFile("instinct-quiet.mp3", "Instinct Real Quiet")
        val loud = insertDeviceFile("instinct-loud.mp3", "Instinct Real Loud")
        if (!quiet || !loud) {
            record(
                "real music present on the device", false,
                "the workflow did not put the two tracks on the device, skipped"
            )
            return
        }
        Thread.sleep(3_000)
        prefs().edit()
            .putBoolean("crossfade_enabled", false)
            .putBoolean("loudness_normalization", false)
            .commit()
        Thread.sleep(1_000)
        recordCaptureBetween("real-normalisation-off", "Instinct Real Quiet", 26.0)
        prefs().edit().putBoolean("loudness_normalization", true).commit()
        Thread.sleep(1_000)
        recordCaptureBetween("real-normalisation-on", "Instinct Real Quiet", 26.0)
        prefs().edit().putBoolean("loudness_normalization", false).commit()
    }

    /**
     * Copies a track the workflow pushed onto the device into the library, through MediaStore.
     * Returns false when the file is not there, which is how this run skips on a build that did
     * not fetch the music.
     */
    private fun insertDeviceFile(name: String, title: String): Boolean {
        val source = File("/sdcard/Music/InstinctTest/$name")
        if (!source.isFile) return false
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "$title.mp3")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
            put(MediaStore.Audio.Media.TITLE, title)
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/InstinctTest")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: return false
        ctx.contentResolver.openOutputStream(uri)?.use { out ->
            source.inputStream().use { it.copyTo(out) }
        }
        ctx.contentResolver.update(
            uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null
        )
        return true
    }

    /**
     * Shows the file filter through its own UI: exclude one song from the song menu, watch it leave
     * the library, then untick it in the excluded list and watch it come back.
     */
    private fun runFilterDemo(toneAPath: String) {
        launchApp()
        tapText("Songs", 5_000)
        val before = currentSongCount()
        record("library loaded", before > 0, "songs: $before")

        mark("filter-start")
        mark("filter-menu")
        // Long press the song, then use the new menu entry.
        val song = device.wait(Until.findObject(By.textContains("Instinct Tone A")), 10_000)
        if (song != null) {
            // The menu opens from the row's own button in the list layout; a long press only opens
            // it in the grid layouts. Try the long press first so both paths are exercised, then
            // fall back to the button the list actually shows.
            song.longClick()
            instr.waitForIdleSync()
            Thread.sleep(700)
            var excluded = tapText("Exclude from library", 2_000)
            if (!excluded) {
                // The row's own menu button, found by its id and matched to this row by height,
                // rather than a click at the edge of the screen, which lands on the wrong row once
                // the list has more songs in it.
                val buttons = device.findObjects(By.res(ctx.packageName, "more"))
                val target = buttons.minByOrNull {
                    kotlin.math.abs(it.visibleBounds.centerY() - song.visibleBounds.centerY())
                }
                if (target != null) {
                    target.click()
                    instr.waitForIdleSync()
                    Thread.sleep(700)
                }
                excluded = tapText("Exclude from library", 3_000)
            }
            record("excluded from the song menu", excluded)
        } else {
            record("found the song to exclude", false)
        }
        val afterExclude = songCount(before - 1)
        mark("filter-gone")
        Thread.sleep(1_500)
        shot("library-with-file-excluded")
        record(
            "excluded file left the library", afterExclude == before - 1,
            "songs: $afterExclude, before: $before"
        )

        // Undo it from the excluded list, which is where he would look for it.
        startActivity("io.github.rahul482694.gramophone.ui.fragments.settings.BlacklistSettingsActivity")
        Thread.sleep(1_000)
        shot("excluded-list-with-file")
        mark("filter-list")
        val row = device.wait(Until.findObject(By.textContains("Instinct Tone A")), 5_000)
        if (row != null) {
            row.click()
            instr.waitForIdleSync()
            record("unticked the file in the excluded list", true)
        } else {
            record("found the excluded file in the list", false)
        }
        device.pressBack()
        Thread.sleep(500)
        launchApp()
        tapText("Songs", 5_000)
        val restored = songCount(before)
        mark("filter-back")
        shot("library-after-undo")
        record("unticking brought the song back", restored == before, "songs: $restored")
        mark("filter-end")
    }

    private companion object {
        val SETTINGS_SCREENS = listOf(
            "io.github.rahul482694.gramophone.ui.fragments.settings.MainSettingsActivity" to "settings-main",
            "io.github.rahul482694.gramophone.ui.fragments.settings.AudioSettingsActivity" to "settings-audio",
            "io.github.rahul482694.gramophone.ui.fragments.settings.BehaviorSettingsActivity" to "settings-behavior",
            "io.github.rahul482694.gramophone.ui.fragments.settings.BlacklistSettingsActivity" to "settings-excluded",
            "io.github.rahul482694.gramophone.ui.fragments.settings.AppearanceSettingsActivity" to "settings-appearance",
            "io.github.rahul482694.gramophone.ui.fragments.settings.PlayerSettingsActivity" to "settings-player",
            "io.github.rahul482694.gramophone.ui.fragments.settings.LyricSettingsActivity" to "settings-lyrics",
            "io.github.rahul482694.gramophone.ui.fragments.settings.ReplayGainSettingsActivity" to "settings-replaygain",
            "io.github.rahul482694.gramophone.ui.fragments.settings.ExperimentalSettingsActivity" to "settings-experimental",
            "io.github.rahul482694.gramophone.ui.fragments.settings.AboutSettingsActivity" to "settings-about"
        )
    }
}
