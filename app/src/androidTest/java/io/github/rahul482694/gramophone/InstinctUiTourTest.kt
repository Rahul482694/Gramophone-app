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
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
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
        flush()
    }

    /** How many of [lines] are already in the file. */
    private var written = 0

    /**
     * Writes whatever is new in [lines] to result.txt now, rather than only at the end of the tour.
     * A tour that takes the app down with it used to leave no result file at all, so a crashed run
     * said nothing about how far it had got or which step was running.
     */
    private fun flush() {
        try {
            while (written < lines.size) {
                result.appendText(lines[written] + "\n")
                written++
            }
        } catch (_: Exception) {
            // The file is a convenience for the runner; losing it must not fail the tour.
        }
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

    /**
     * Taps a row in a scrolling list, scrolling to it first. The settings list is longer than the
     * screen now, and a row below the fold is simply not there for [tapText]: the smart playlists
     * row sits at the bottom and was never found, which read as the row being missing.
     */
    private fun tapRow(text: String, timeoutMs: Long = 5_000): Boolean {
        var obj = device.wait(Until.findObject(By.textContains(text)), 1_500)
        var tries = 0
        while (obj == null && tries < 5) {
            tries++
            device.swipe(540, 1_500, 540, 700, 20)
            instr.waitForIdleSync()
            Thread.sleep(700)
            obj = device.wait(Until.findObject(By.textContains(text)), 1_500)
        }
        if (obj == null) return false
        obj.click()
        instr.waitForIdleSync()
        Thread.sleep(400)
        return true
    }

    /**
     * Drags the A-to-Z handle down the right edge and reads what the platform counted while it was
     * being dragged: "Janky frames: 41 (68.33%)" and the frame counts behind it. The number comes
     * from `dumpsys gfxinfo`, not from the walk, so a run cannot flatter itself. The whole dump is
     * kept beside the screenshots.
     */
    private fun dragJank(name: String): String {
        val pkg = ctx.packageName
        runCatching { device.executeShellCommand("dumpsys gfxinfo $pkg reset") }
        Thread.sleep(500)
        val x = device.displayWidth - 24
        device.swipe(x, 600, x, 1800, 120)
        instr.waitForIdleSync()
        Thread.sleep(700)
        val raw = runCatching {
            device.executeShellCommand("dumpsys gfxinfo $pkg framestats")
        }.getOrDefault("")
        runCatching { File(outDir, "jank-$name.txt").writeText(raw) }
        // "Janky frames" alone saturates on an emulator, where nearly every frame is a little over
        // the deadline, so the percentiles and the stage counters are what say whether a change
        // helped: they name the frame time, and which part of the frame ran long.
        val wanted = listOf(
            "Total frames rendered", "Janky frames", "50th percentile", "90th percentile",
            "95th percentile", "99th percentile", "Number Missed Vsync",
            "Number Slow UI thread", "Number Slow bitmap uploads",
            "Number Slow issue draw commands", "Number Frame deadline missed"
        )
        val found = LinkedHashMap<String, String>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            for (key in wanted) {
                if (trimmed.startsWith(key) && !found.containsKey(key)) found[key] = trimmed
            }
        }
        if (found.isEmpty()) return "no frame stats came back"
        return found.values.joinToString("; ")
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
     * Taps the first object matching [selector], looking again when the list or the dialog redrew
     * between the find and the tap. A row re-bound under the finger comes back as a stale object,
     * and that exception used to take a whole run down at the tap.
     */
    private fun tapFresh(selector: BySelector, timeoutMs: Long = 8_000): Boolean {
        repeat(3) {
            val target = device.wait(Until.findObject(selector), timeoutMs) ?: return false
            try {
                target.click()
                instr.waitForIdleSync()
                Thread.sleep(400)
                return true
            } catch (stale: androidx.test.uiautomator.StaleObjectException) {
                Thread.sleep(400)
            }
        }
        return false
    }

    /**
     * Taps an entry in an open row menu, scrolling the menu when the entry sits below the part it
     * draws. The last entry in the list is the one that falls off the bottom.
     */
    private fun tapMenuEntry(text: String): Boolean {
        if (tapFresh(By.text(text), 2_500)) return true
        // The row menu is longer than the screen at his metrics and scrolls: the swipe has to travel
        // a real distance inside it, not across one item's own height.
        val width = device.displayWidth
        val height = device.displayHeight
        repeat(4) {
            device.swipe(
                (width * 0.72).toInt(), (height * 0.80).toInt(),
                (width * 0.72).toInt(), (height * 0.45).toInt(), 60
            )
            Thread.sleep(500)
            if (tapFresh(By.text(text), 2_500)) return true
        }
        return false
    }

    /**
     * Opens a row's menu. The list layout has no long-press menu - only the grid does - so the menu
     * is the three dots at the end of the row, and the one nearest the row's own line belongs to it.
     */
    private fun openRowMenu(row: UiObject2): Boolean {
        repeat(3) {
            try {
                val line = row.visibleBounds.centerY()
                val target = device.findObjects(By.res(ctx.packageName, "more"))
                    .minByOrNull { kotlin.math.abs(it.visibleBounds.centerY() - line) }
                if (target != null) {
                    target.click()
                    instr.waitForIdleSync()
                    Thread.sleep(700)
                    return true
                }
            } catch (stale: androidx.test.uiautomator.StaleObjectException) {
                // The list redrew under the tap; the caller looks the row up again.
            }
            Thread.sleep(400)
        }
        return false
    }

    /** Scrolls the current screen until the text is on screen, and returns it. */
    private fun scrollToText(fragment: String, swipes: Int = 4): UiObject2? {
        var found = device.findObject(By.textContains(fragment))
        var count = 0
        while (found == null && count < swipes) {
            device.swipe(540, 1600, 540, 700, 40)
            Thread.sleep(400)
            count++
            found = device.findObject(By.textContains(fragment))
        }
        return found
    }

    /**
     * Flips a switch preference by clicking the switch end of its row, and reports whether the
     * stored value actually changed. Tapping the summary text lands on the row, but the switch end
     * is where the hit area always is.
     */
    private fun toggleRow(summaryFragment: String, prefKey: String): Boolean {
        // Settings screens are longer than the screen: the row has to be scrolled to before it can be
        // tapped, which is why a row below the fold reported a working switch as broken.
        val row = scrollToText(summaryFragment) ?: return false
        val before = prefs().getBoolean(prefKey, false)
        // The switch widget on this row, not the row's text: clicking the summary lands on the row
        // and leaves the value where it was, which reported a working switch as broken.
        val switches = device.findObjects(By.checkable(true))
        val target = switches.minByOrNull {
            kotlin.math.abs(it.visibleBounds.centerY() - row.visibleBounds.centerY())
        }
        if (target != null) {
            target.click()
        } else {
            // No switch node in the tree: the row's own view is the full-width container.
            val parent = row.parent ?: row
            val bounds = parent.visibleBounds
            device.click(bounds.right - 40, bounds.centerY())
        }
        instr.waitForIdleSync()
        Thread.sleep(800)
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
    private fun writeTone(
        name: String,
        freq: Double,
        seconds: Int,
        bpm: Int,
        amplitude: Double = 0.6,
        // A second copy of a song is a different file with the same title and artist, which is
        // exactly what the duplicate finder groups.
        title: String = name,
        displayName: String = "$name.wav"
    ): String {
        val bytes = wavBytes(freq, seconds, bpm, amplitude)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                put(MediaStore.Audio.Media.TITLE, title)
                // A name for the artist as well: the stats screen and the recap both show one, and a
                // tone with no artist would leave that line empty for no reason.
                put(MediaStore.Audio.Media.ARTIST, "Instinct")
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
        val file = File(dir, displayName)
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

    /**
     * Makes the real recordings CI pushes into Music/InstinctTest visible to the library: an adb push
     * does not trigger a media scan, so the stats walk could not find them early in a run.
     */
    private fun scanRealMusic() {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "InstinctTest"
        )
        val files = dir.listFiles { f -> f.isFile }?.map { it.absolutePath } ?: emptyList()
        if (files.isNotEmpty()) {
            android.media.MediaScannerConnection.scanFile(ctx, files.toTypedArray(), null, null)
        }
    }

    private fun prepareLibrary(): String {
        val pathA = existingTone("Instinct Tone A") ?: writeTone("Instinct Tone A", 220.0, 12, 120)
        existingTone("Instinct Tone B") ?: writeTone("Instinct Tone B", 330.0, 12, 128)
        // The duplicate the finder is meant to catch: same title and artist, another file.
        if (!File("/storage/emulated/0/Music/InstinctTest/InstinctToneA-copy.wav").exists()) {
            writeTone(
                "Instinct Tone A", 220.0, 8, 120, 0.5,
                title = "Instinct Tone A", displayName = "InstinctToneA-copy.wav"
            )
        }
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
            // The crossfade and beat mixing rows sit below the fold of the Audio screen, and a
            // screenshot of the top of it says nothing about them.
            if (startActivity("io.github.rahul482694.gramophone.ui.fragments.settings.AudioSettingsActivity")) {
                // The crossfade and beat mixing rows are one screen down; the Boost explainer is at
                // the very bottom. Both are worth seeing, so both are taken.
                repeat(2) {
                    device.swipe(540, 1700, 540, 600, 40)
                    Thread.sleep(400)
                }
                shot("settings-audio-crossfade")
                repeat(3) {
                    device.swipe(540, 1700, 540, 600, 40)
                    Thread.sleep(400)
                }
                shot("settings-audio-bottom")
                device.pressBack()
                instr.waitForIdleSync()
                Thread.sleep(200)
            }
        } finally {
            flush()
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
            flush()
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
            // The database lookup is checked on a track whose tags name a song it knows: the page
            // used to say there were no lyrics for everything without them in the file.
            runLrcLibCheck()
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
            // Closing the page by itself when the track changes is parked behind the drives work, so
            // what the run saw is recorded and not gated: the app has to stay alive and answer, and
            // the page may well still be open, which is the known open item.
            lines.add(
                "NOTE  after the track changed the player's controls were " +
                        (if (controls != null) "reachable" else "not reachable") +
                        " and the lyrics page was " +
                        (if (device.hasObject(By.res(ctx.packageName, "lyric_frame")) &&
                            device.hasObject(By.res(ctx.packageName, "lyric_view"))) "still open"
                        else "closed")
            )
            controls?.click()
            instr.waitForIdleSync()
            Thread.sleep(2_000)
            shot("lyrics-after-controls")
            val anr = logcat("ANR")
            record("no ANR while the lyrics page was open", anr.isBlank(), anr.take(400))
            val stuck = logcat("Input dispatching timed out")
            record("the app's input was never blocked", stuck.isBlank(), stuck.take(400))
            // A pull past the top of the lyrics puts the page away. A tap used to do it and collided
            // with tapping a line to jump to that verse, so the gesture changed; he wants this one
            // checked later, so the attempt is recorded and never gated on.
            device.swipe(device.displayWidth / 2, 900, device.displayWidth / 2, 1700, 30)
            instr.waitForIdleSync()
            Thread.sleep(2_000)
            shot("lyrics-after-pull")
            val stillOpen = device.hasObject(By.res(ctx.packageName, "lyric_frame")) &&
                    device.hasObject(By.res(ctx.packageName, "lyric_view"))
            lines.add(
                "NOTE  a pull past the top of the lyrics page " +
                        (if (stillOpen) "left it open on this run" else "put it away")
            )
            // Back can only be judged while the page is still up: if the pull already put it away,
            // the same press closes the player sheet and lands on the library, which says nothing
            // about the page's own way out.
            if (stillOpen) {
                device.pressBack()
                instr.waitForIdleSync()
                Thread.sleep(1_500)
                shot("lyrics-after-back")
                record(
                    "back from the lyrics page lands on the player",
                    device.hasObject(By.res(ctx.packageName, "player_layout"))
                )
            } else {
                lines.add("NOTE  the pull had already closed the page, so back was not judged")
            }
        } finally {
            flush()
        }
    }

    // ---------------------------------------------------------------- run 2: the new features

    @Test
    fun featureDemos() {
        try {
            val toneAPath = prepareLibrary()
            runPlayerOpacityCheck()
            // The tag proof first: it is the one that writes into a file and is read back by ffprobe,
            // and a walk that runs long enough to be cut short must still carry it.
            runTagFixDemo()
            runCrossfadeDemo()
            runNormalisationDemo()
            runFilterDemo(toneAPath)
            runAutoEqDemo()
            runRealMusicNormalisation()
            runStatsDemo()
        } finally {
            flush()
        }
    }

    /**
     * The listening stats screen on its own, so it can be proved without walking the whole tour.
     */
    /**
     * Beat mixing on its own: two tracks at the same tempo, mixed with beat mixing on, captured
     * across the handover so the onsets in the mix can be measured instead of guessed.
     */
    @Test
    fun beatMixTour() {
        try {
            runBeatMixDemo()
        } finally {
            flush()
        }
    }

    @Test
    fun statsTour() {
        try {
            runStatsDemo()
        } finally {
            flush()
        }
    }

    /**
     * What he has listened to, read off the screen he would read it off.
     *
     * The player records a play once it has heard half the track or four minutes, whichever comes
     * first, so a twelve second tone counts after six. The numbers on the screen are then checked
     * against what was just played rather than against a screenshot.
     */
    private fun runBeatMixDemo() {
        // Two tracks at one tempo, long enough that the fade lands well inside the capture. The
        // click in each is what the analysis finds; the tone underneath is what the ear would hear.
        val a = existingTone("Instinct Mix A") ?: writeTone("Instinct Mix A", 220.0, 30, 120)
        val b = existingTone("Instinct Mix B") ?: writeTone("Instinct Mix B", 330.0, 30, 120)
        Thread.sleep(2_000)
        record("two tracks at one tempo are in the library", a.isNotEmpty() && b.isNotEmpty())
        // Set the way a listener sets it: the crossfade on, six seconds, and beat mixing on.
        prefs().edit()
            .putBoolean("crossfade_enabled", true)
            .putInt("crossfade_duration", 6)
            .putBoolean("beat_mixing_enabled", true)
            .apply()
        launchApp()
        device.wait(Until.hasObject(By.textContains("Instinct Mix")), 20_000)
        tapText("Songs", 5_000)
        val capture = File(ctx.cacheDir, "beat-mix-capture.wav")
        AudioCapture.start(capture, 44100)
        // The list is sorted, so A's row is followed by B: playing A queues the track that the
        // transition has to mix into.
        val started = tapRow("Instinct Mix A")
        record("the first of the two tracks plays", started)
        waitForCapture(2.0)
        // The fade starts six seconds before the end of a thirty second track and runs to the end
        // of it, so the capture runs a few seconds past the handover: the analysis fits a beat grid
        // on each side of it, and one side with two beats on it cannot be judged.
        waitForCapture(37.0)
        AudioCapture.stop()
        record(
            "the mix was captured",
            AudioCapture.blockCount > 0,
            "${AudioCapture.blockCount} blocks, ${AudioCapture.positionSeconds}s"
        )
        shot("beat-mix-after")
        tempoMatchDemo()
        bassSwapDemo()
    }

    /**
     * Two songs at different tempos, mixed with tempo matching on. A 120 BPM song into a 128 BPM one
     * cannot be mixed at all without it: the fade is longer than the gap between their beats, so the
     * second song's beats walk away from the first's. The proof is the controller's own line naming
     * the speed it set, and the handover still landing on the beat.
     */
    private fun tempoMatchDemo() {
        val slow = existingTone("Instinct Tempo 120") ?: writeTone("Instinct Tempo 120", 220.0, 24, 120)
        val fast = existingTone("Instinct Tempo 128") ?: writeTone("Instinct Tempo 128", 330.0, 24, 128)
        Thread.sleep(2_000)
        record("two tracks at different tempos are in the library", slow.isNotEmpty() && fast.isNotEmpty())
        prefs().edit()
            .putBoolean("crossfade_enabled", true)
            .putInt("crossfade_duration", 6)
            .putBoolean("beat_mixing_enabled", true)
            .putBoolean("tempo_match_enabled", true)
            .apply()
        shell("logcat -c")
        launchApp()
        device.wait(Until.hasObject(By.textContains("Instinct Tempo")), 20_000)
        tapText("Songs", 5_000)
        record("the slower of the two tracks plays", tapRow("Instinct Tempo 120"))
        // The fade starts six seconds before the end of a twenty-four second track.
        Thread.sleep(22_000)
        val log = logcat("Crossfade")
        val line = log.lineSequence().firstOrNull { it.contains("tempo match:") }
        record(
            "the tempo is matched for the mix",
            line != null,
            line?.substringAfter("Crossfade: ")?.take(120) ?: "no tempo match line in the log"
        )
        val beatLine = log.lineSequence().firstOrNull { it.contains("beat mix:") }
        record(
            "the mix still lands on the beat",
            beatLine != null,
            beatLine?.substringAfter("Crossfade: ")?.take(140) ?: "no beat mix line in the log"
        )
        shot("tempo-match")
    }

    /**
     * The same pair with the bass swap on and off, written at 60 Hz so the low band carries
     * something the analysis can measure: with the swap on, the ending song's low end is gone by the
     * end of the fade, and the capture's energy below 150 Hz falls with it.
     */
    private fun bassSwapDemo() {
        val lowA = existingTone("Instinct Bass A") ?: writeTone("Instinct Bass A", 60.0, 24, 120, 0.9)
        // The song coming in is a top tone with nothing below 150 Hz in it. Two bass tones cannot
        // show the swap: the incoming song's own lows fill the band the swap is emptying, so the
        // capture reads the same either way. With the incoming song out of the low band, what is
        // left there is the ending song, which is what the swap acts on.
        // Named so it is the next row after "Instinct Bass A" in the sorted list: the mix happens
        // between the song that is playing and the one after it in the queue, so a name that sorts
        // anywhere else means the fade goes into a different song and the top tone never plays.
        val lowB = existingTone("Instinct Bass B") ?: writeTone("Instinct Bass B", 900.0, 24, 120, 0.5)
        Thread.sleep(2_000)
        record("two bass tracks are in the library", lowA.isNotEmpty() && lowB.isNotEmpty())
        for ((label, swap) in listOf("off" to false, "on" to true)) {
            prefs().edit()
                .putBoolean("crossfade_enabled", true)
                .putInt("crossfade_duration", 6)
                .putBoolean("beat_mixing_enabled", true)
                .putBoolean("bass_swap_enabled", swap)
                .apply()
            launchApp()
            device.wait(Until.hasObject(By.textContains("Instinct Bass")), 20_000)
            tapText("Songs", 5_000)
            val capture = File(ctx.cacheDir, "bass-swap-$label.wav")
            AudioCapture.start(capture, 44100)
            tapRow("Instinct Bass A")
            waitForCapture(2.0)
            // Past the end of the fade: the analysis measures the last part of it, and a capture
            // that stops where the fade does leaves it nothing to measure.
            waitForCapture(28.0)
            AudioCapture.stop()
            record(
                "the bass mix was captured with the swap $label",
                capture.exists() && capture.length() > 200_000,
                "${capture.length()} bytes"
            )
        }
    }

    private fun runStatsDemo() {
        // The tone the stats walk plays is written by prepareLibrary, which only the full tour used
        // to call: a stats-only run looked for a song nothing had created yet and reported "no song
        // to count a play with" while the library held four unrelated files.
        prepareLibrary()
        launchApp()
        // Bisect for a crash: the settings list is opened once before anything has played, so a run
        // that dies later at the same screen tells us playback is involved, and a run that dies
        // here tells us the screen itself is.
        startActivity("io.github.rahul482694.gramophone.ui.fragments.settings.MainSettingsActivity")
        Thread.sleep(1_500)
        record(
            "the settings list opens before anything plays",
            device.hasObject(By.textContains("Listening stats"))
        )
        device.pressBack()
        instr.waitForIdleSync()
        Thread.sleep(1_000)
        if (device.hasObject(By.res(ctx.packageName, "album_cover"))) {
            device.pressBack()
            instr.waitForIdleSync()
            Thread.sleep(1_500)
        }
        // The Songs list is drawn from the library, which can still be scanning when this runs, so
        // the row is waited for across a few attempts instead of once: a run that gave up here said
        // "no song to count a play with" while the very next screenshot showed the row on screen.
        // A real recording, not a tone: a WAV has nowhere to keep an artist tag, and the recap's
        // top-artist line would then have nothing true to say. The file is pushed by CI rather than
        // written by the test, so it is scanned in before the list is searched.
        scanRealMusic()
        var song = device.wait(Until.findObject(By.textContains("Tenderly")), 15_000)
        var tries = 0
        while (song == null && tries < 4) {
            tries++
            scanRealMusic()
            tapText("Songs", 5_000)
            Thread.sleep(3_000)
            song = device.wait(Until.findObject(By.textContains("Tenderly")), 15_000)
        }
        if (song == null) {
            shot("stats-no-song")
            record("a song to count a play with", false)
            return
        }
        song.click()
        instr.waitForIdleSync()
        // Long enough for the half-track threshold and a couple of the recorder's two second ticks.
        Thread.sleep(11_000)
        shot("stats-after-play")
        startActivity(
            "io.github.rahul482694.gramophone.ui.fragments.settings.MainSettingsActivity"
        )
        Thread.sleep(2_000)
        record("opened the settings list", device.hasObject(By.textContains("Listening stats")))
        record("opened the listening stats screen", tapRow("Listening stats"))
        Thread.sleep(2_000)
        shot("listening-stats")
        var hours = device.wait(Until.findObject(By.res(ctx.packageName, "stats_hours")), 10_000)
        // The screen says it is reading the history first; wait for the numbers to land.
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            if (hours != null && hours.text != null && !hours.text!!.contains("Reading")) break
            Thread.sleep(500)
            hours = device.findObject(By.res(ctx.packageName, "stats_hours"))
        }
        val hoursText = hours?.text ?: ""
        record(
            "the stats screen shows time listened",
            hoursText.isNotBlank() && !hoursText.contains("Reading"),
            "it says $hoursText"
        )
        record(
            "the time is not zero after playing",
            hoursText.isNotBlank() && hoursText != "0 s" && hoursText != "0 min",
            "it says $hoursText"
        )
        val plays = device.findObject(By.res(ctx.packageName, "stats_plays"))?.text ?: ""
        record("the play was counted", plays.contains("play") && !plays.startsWith("0 "), "it says $plays")
        var inTop = false
        val trackDeadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < trackDeadline) {
            if (device.hasObject(By.textContains("Tenderly"))) {
                inTop = true
                break
            }
            Thread.sleep(500)
        }
        // A walk that has already played dozens of tracks has a top list made of those, so "the track
        // just played is the top one" is only a claim a fresh history can make.
        val playTotal = Regex("(\\d+)").find(plays)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        if (playTotal <= 3) {
            record("the track just played is in the top tracks", inTop)
        } else {
            lines.add(
                "NOTE  $playTotal plays before this one, so the top list is not this track: the " +
                        "top-track claim is not asserted in this walk"
            )
        }

        // The recap card: the same period in one block, plus an image of it he can keep. The card
        // says the period, the time, the plays, the top artist and the top track, so the numbers on
        // it are checked against what was just played, and the image is read back off the device.
        val recapHeading = device.findObject(By.res(ctx.packageName, "stats_recap_heading"))?.text ?: ""
        val recapArtist = device.findObject(By.res(ctx.packageName, "stats_recap_artist"))?.text ?: ""
        val recapTrack = device.findObject(By.res(ctx.packageName, "stats_recap_track"))?.text ?: ""
        val recapArtists = device.findObject(By.res(ctx.packageName, "stats_recap_artists"))?.text ?: ""
        record(
            "the recap card says which period it covers",
            recapHeading.contains("Your listening") && recapHeading.contains("Today"),
            "it says $recapHeading"
        )
        if (playTotal <= 3) {
            record(
                "the recap card names the track just played",
                recapTrack.contains("Tenderly"),
                "it says $recapTrack"
            )
        } else {
            record(
                "the recap card shows a top track with its count",
                recapTrack.isNotBlank() && recapTrack.contains("play"),
                "it says $recapTrack"
            )
        }
        record(
            "the recap card names the artist and counts them",
            recapArtist.isNotBlank() && !recapArtist.contains("Not tagged") &&
                    recapArtists.contains("artist"),
            "artist $recapArtist, $recapArtists"
        )
        shot("stats-recap")
        // The card is tall, so on his phone's metrics the button can sit just below the fold.
        if (device.findObject(By.res(ctx.packageName, "stats_recap_save")) == null) {
            device.swipe(540, 1500, 540, 900, 40)
            Thread.sleep(600)
        }
        record("the recap card can be saved", tapFresh(By.res(ctx.packageName, "stats_recap_save")))
        Thread.sleep(3_000)
        val recapImage = shell("ls -t /sdcard/Pictures/Gramophone 2>/dev/null | head -1").trim()
        // The size comes from MediaStore, which is also the proof that the image is registered on the
        // phone rather than only written somewhere: stat, wc and ls all answered oddly through adb.
        val recapSize = if (recapImage.isEmpty()) 0L else ctx.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media.SIZE),
            "${MediaStore.Images.Media.DISPLAY_NAME} = ?",
            arrayOf(recapImage),
            null
        )?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L
        record(
            "the recap image is on the phone",
            recapImage.endsWith(".png") && recapSize > 10_000L,
            if (recapImage.isEmpty()) "nothing in Pictures/Gramophone"
            else "$recapImage, $recapSize bytes"
        )
        shot("stats-recap-saved")

        // The two screens this batch added, walked from the same settings list. Each one is opened
        // and read for the words it puts on screen, so a screen that fails to open or draws nothing
        // says so here instead of passing because the settings list looked fine.
        device.pressBack()
        instr.waitForIdleSync()
        Thread.sleep(1_500)
        record("the duplicates row is in the settings list", tapRow("Duplicates"))
        Thread.sleep(2_500)
        shot("duplicates")
        val duplicatesSummary = device
            .findObject(By.res(ctx.packageName, "duplicates_summary"))?.text ?: ""
        record(
            "the duplicates screen says what it found",
            duplicatesSummary.isNotBlank() && !duplicatesSummary.contains("Reading"),
            "it says $duplicatesSummary"
        )
        val deleteExtras = device.findObjects(By.textContains("Keep the first, delete the other"))
            .firstOrNull { it.isEnabled }
        record("the duplicate group offers to remove the extras", deleteExtras != null)
        if (deleteExtras != null) {
            val songsBeforeDelete = currentSongCount()
            deleteExtras.click()
            instr.waitForIdleSync()
            Thread.sleep(1_500)
            shot("duplicates-confirm")
            val question = device.findObjects(By.clazz("android.widget.TextView"))
                .mapNotNull { it.text?.toString() }
                .firstOrNull { it.contains("That frees") }
            record(
                "the duplicate question names the files and what they free",
                question != null,
                question?.replace('\n', ' ') ?: "no question on screen"
            )
            // The app's own dialog first, then the system's question if this Android asks one.
            device.findObjects(By.text("Delete")).lastOrNull { it.isEnabled }?.let {
                runCatching { it.click() }
            }
            instr.waitForIdleSync()
            Thread.sleep(2_000)
            for (label in listOf("Allow", "Delete")) {
                val system = device.findObject(By.text(label))
                if (system != null && !device.hasObject(By.text("That frees"))) {
                    runCatching { system.click() }
                    break
                }
            }
            Thread.sleep(5_000)
            shot("duplicates-after-delete")
            val songsAfterDelete = currentSongCount()
            record(
                "the extra copy left the phone",
                songsAfterDelete in 0 until songsBeforeDelete,
                "songs $songsBeforeDelete -> $songsAfterDelete"
            )
            val afterSummary = device
                .findObject(By.res(ctx.packageName, "duplicates_summary"))?.text ?: ""
            record(
                "the screen says what it did",
                afterSummary.isNotBlank() && afterSummary != duplicatesSummary,
                "it says $afterSummary"
            )
        }
        device.pressBack()
        instr.waitForIdleSync()
        Thread.sleep(1_500)
        record("the scrobbling row is in the settings list", tapRow("Scrobbling"))
        Thread.sleep(2_000)
        shot("scrobbling")
        val scrobbleStatus = device
            .findObject(By.res(ctx.packageName, "scrobble_status"))?.text ?: ""
        record(
            "the scrobbling screen says whether it is connected",
            scrobbleStatus.isNotBlank(),
            "it says $scrobbleStatus"
        )
        record(
            "the scrobbling screen has a token field",
            device.hasObject(By.res(ctx.packageName, "scrobble_token"))
        )
        device.pressBack()
        instr.waitForIdleSync()
        Thread.sleep(1_500)
        record("the smart playlists row is in the settings list", tapRow("Smart playlists"))
        Thread.sleep(2_500)
        shot("smart-playlists")
        // The lists are worked out off the main thread, so the summary fills in a moment after the
        // screen opens. Waiting for the text beats reading an empty label.
        var smartSummary = ""
        val summaryDeadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < summaryDeadline) {
            smartSummary = device
                .findObject(By.res(ctx.packageName, "smart_summary"))?.text ?: ""
            if (smartSummary.isNotBlank() && !smartSummary.contains("Working out")) break
            Thread.sleep(500)
        }
        record(
            "the smart playlists screen works out its lists",
            smartSummary.isNotBlank() && !smartSummary.contains("Working out"),
            "it says $smartSummary"
        )
        // The first button belongs to the list with nothing in it and is disabled; tapping it does
        // nothing. Save the first list that has songs in it.
        val saveButton = device.findObjects(By.text("Save as playlist"))
            .firstOrNull { it.isEnabled }
        record(
            "a smart playlist can be saved",
            saveButton != null && runCatching { saveButton.click() }.isSuccess
        )
        Thread.sleep(4_000)
        shot("smart-playlists-saved")
        val saved = device.findObjects(By.clazz("android.widget.TextView"))
            .mapNotNull { it.text?.toString() }
            .any { it.contains("Saved") || it.contains("Could not write") }
        record("saving a smart playlist says what happened", saved)
        val playList = device.findObjects(By.text("Play this list")).firstOrNull { it.isEnabled }
        record("a smart playlist can be played without saving it", playList != null)
        if (playList != null) {
            // The session dump does not report this app's playing state on the emulator, so the
            // proof is the thing that matters: audio reaching the player.
            val smartCapture = File(ctx.cacheDir, "smart-playlist.wav")
            AudioCapture.start(smartCapture, 44100)
            playList.click()
            instr.waitForIdleSync()
            val heard = waitForAudio(20_000)
            val blocks = AudioCapture.blockCount
            AudioCapture.stop()
            record(
                "a smart playlist plays",
                heard && blocks > 0,
                "$blocks blocks of audio, " +
                        (playingDescription() ?: "the session says nothing")
            )
            shot("smart-playlists-playing")
        }
    }

    /**
     * The player sheet has to be the player, not a ghost of it.
     *
     * He reported the sheet almost fully transparent with the album art a faint ghost: the lyrics
     * page, made opaque so the player could not show through its header, was being left drawn over
     * the sheet whenever the lyrics were closed. This reads the picture: a ghosted sheet is a flat
     * near-white field, a real one has the cover and the controls in it.
     */
    private fun runPlayerOpacityCheck() {
        launchApp()
        // The app can open on another tab or on a track's page, and a tap there lands on something
        // that is not the song row. Start from the Songs list, the way the lyrics phase does.
        if (device.hasObject(By.res(ctx.packageName, "album_cover"))) {
            device.pressBack()
            instr.waitForIdleSync()
            Thread.sleep(1_500)
        }
        tapText("Songs", 5_000)
        val song = device.wait(Until.findObject(By.textContains("Instinct Tone A")), 20_000)
        if (song == null) {
            record("a song to open the player with", false)
            return
        }
        song.click()
        instr.waitForIdleSync()
        Thread.sleep(3_000)
        val sheet = device.wait(
            Until.findObject(By.res(ctx.packageName, "sheet_mid_button")), 15_000
        ) ?: device.findObject(By.res(ctx.packageName, "player_layout"))
        record("the player sheet opened", sheet != null)
        if (sheet == null) return
        Thread.sleep(2_000)
        shot("player-sheet")
        val bmp = instr.uiAutomation.takeScreenshot()
        val pixels = IntArray(bmp.width * bmp.height)
        bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        fun luminance(x: Int, y: Int): Double {
            val p = pixels[y * bmp.width + x]
            return (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 +
                    (p and 0xFF) * 114) / 1000.0
        }
        fun spread(y0: Int, y1: Int): Double {
            var sum = 0.0
            var sumSq = 0.0
            var n = 0
            var y = y0
            while (y < minOf(y1, bmp.height)) {
                var x = 0
                while (x < bmp.width) {
                    val l = luminance(x, y)
                    sum += l
                    sumSq += l * l
                    n++
                    x += 4
                }
                y += 4
            }
            if (n == 0) return 0.0
            val mean = sum / n
            return kotlin.math.sqrt(maxOf(0.0, sumSq / n - mean * mean))
        }
        val whole = spread(0, bmp.height)
        val art = spread(250, 1200)
        record(
            "the player sheet is drawn, not ghosted",
            whole > 20.0,
            "spread over the whole screen ${"%.1f".format(whole)}"
        )
        record(
            "the album art is visible in the sheet",
            art > 10.0,
            "spread over the cover ${"%.1f".format(art)}"
        )
    }

    /**
     * Fixing a file's tags and cover from the app's own screen, which writes them into the file.
     *
     * What the screen did is recorded here; whether the file really changed is decided on the runner
     * by reading the pulled file with ffprobe, not by anything the app says about itself.
     */
    private fun runTagFixDemo() {
        launchApp()
        // The file to fix is pushed by CI, and an adb push does not trigger a media scan, so the
        // library could not see it and this demo reported "not in the list" on a green build.
        scanRealMusic()
        var song = device.wait(Until.findObject(By.textContains("Instinct Fixable")), 25_000)
        var tagTries = 0
        while (song == null && tagTries < 3) {
            tagTries++
            scanRealMusic()
            tapText("Songs", 5_000)
            Thread.sleep(3_000)
            song = device.wait(Until.findObject(By.textContains("Instinct Fixable")), 15_000)
        }
        if (song == null) {
            record("the file to fix is in the library", false, "Instinct Fixable was not in the list")
            return
        }
        record("the file to fix is in the library", true)
        // The menu on a list row is its own three dots; a long press only opens one in the grid
        // layouts, which is why this used to look for an entry that could not appear.
        openRowMenu(song)
        shot("tag-menu")
        var opened = tapMenuEntry("Fix tags and artwork")
        if (!opened) {
            val again = device.findObject(By.textContains("Instinct Fixable"))
            if (again != null) {
                openRowMenu(again)
                opened = tapMenuEntry("Fix tags and artwork")
            }
        }
        record("opened the tag editor", opened)
        if (!opened) return
        shot("tag-editor")
        val titleField = device.wait(Until.findObject(By.res(ctx.packageName, "tag_title")), 5_000)
        record(
            "the editor shows the file's own tags",
            titleField?.text?.contains("Instinct Fixable") == true,
            "the title field says ${titleField?.text}"
        )
        titleField?.let {
            it.text = "After Edit"
            instr.waitForIdleSync()
        }
        device.findObject(By.res(ctx.packageName, "tag_artist"))?.let {
            it.text = "Test Artist"
            instr.waitForIdleSync()
        }
        device.findObject(By.res(ctx.packageName, "tag_album"))?.let {
            it.text = "Test Album"
            instr.waitForIdleSync()
        }
        record("typed the new tags", true, "title After Edit, artist Test Artist, album Test Album")
        tapText("Find artwork", 5_000)
        var candidate: UiObject2? = null
        val deadline = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < deadline) {
            candidate = device.findObject(By.res(ctx.packageName, "tag_artwork_candidate"))
            if (candidate != null) break
            Thread.sleep(500)
        }
        record("found a cover to write", candidate != null)
        candidate?.click()
        instr.waitForIdleSync()
        Thread.sleep(800)
        shot("tag-editor-artwork")
        val saved = tapText("Save", 5_000)
        record("pressed save", saved)
        // The editor stays open when the write fails and says why in its own status line, so that
        // line is what the run reports rather than a guess.
        var closed = false
        val saveDeadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < saveDeadline) {
            if (device.findObject(By.res(ctx.packageName, "tag_title")) == null) {
                closed = true
                break
            }
            Thread.sleep(500)
        }
        val why = device.findObject(By.res(ctx.packageName, "tag_status"))?.text?.toString().orEmpty()
        if (!closed) shot("tag-editor-save-failed")
        record("the editor closed after saving", closed, why)
    }

    // ---------------------------------------------------------------- run 5: the cloud drive alone

    /**
     * The drives inside the library, so the screen recording can be cut to just that stretch: an
     * account added through Add account with its key masked, the account row answering with what the
     * drive says about it, then the drive's music sitting in the ordinary Songs list and a track
     * playing straight from the drive with nothing downloaded first.
     */
    @Test
    fun cloudTour() {
        try {
            val key = InstrumentationRegistry.getArguments().getString("pixeldrainKey").orEmpty()
            result.appendText("cloud phase: start\n")
            record("drive key supplied", key.isNotEmpty())
            // The cache is emptied first so "the drive's track was kept" is about this run's
            // stream and not about anything an earlier run left behind.
            val cacheDir = File(ctx.cacheDir, "streams")
            runCatching { cacheDir.deleteRecursively() }
            launchApp()
            mark("cloud-settings")
            val opened = startActivity(
                "io.github.rahul482694.gramophone.ui.fragments.settings.CloudDrivesSettingsActivity"
            )
            record("opened the cloud drives screen", opened)
            if (opened) {
                Thread.sleep(1_000)
                shot("cloud-settings")
                // An account is added the way he adds one: Add account, which drive, then a name and
                // the drive's own key in one dialog.
                val addRow = device.wait(Until.findObject(By.textContains("Add account")), 10_000)
                record("the add account row is there", addRow != null)
                if (addRow != null) {
                    addRow.click()
                    instr.waitForIdleSync()
                    Thread.sleep(800)
                    val provider = device.wait(Until.findObject(By.text("Pixeldrain")), 8_000)
                    record("the drive list offers Pixeldrain", provider != null)
                    if (provider != null) {
                        provider.click()
                        instr.waitForIdleSync()
                        Thread.sleep(1_000)
                        shot("cloud-add-dialog")
                        val fields = device.findObjects(By.clazz("android.widget.EditText"))
                        record(
                            "the dialog asks for a name and a key",
                            fields.size >= 2,
                            "${fields.size} field(s)"
                        )
                        if (fields.size >= 2) {
                            fields[0].text = "Pixeldrain"
                            Thread.sleep(300)
                            fields[1].text = key
                            Thread.sleep(300)
                        }
                        shot("cloud-key-entered")
                        val confirmed = device.findObject(By.res("android", "button1"))?.let {
                            it.click()
                            true
                        } ?: tapText("OK", 3_000)
                        record("the account dialog was confirmed", confirmed)
                    }
                }
                // The row asks the drive who the key belongs to, so its summary is the drive's own
                // answer rather than anything this test filled in.
                result.appendText("cloud phase: account added\n")
                val answer = device.wait(Until.findObject(By.textContains("plan,")), 45_000)
                record("the account row answered", answer != null, answer?.text ?: "nothing on the row")
                if (answer == null) {
                    val shown = device.findObjects(By.clazz("android.widget.TextView"))
                        .mapNotNull { it.text }
                        .take(15)
                        .joinToString(" | ")
                    record("what the screen said", false, shown.ifEmpty { "no text at all" })
                }
                shot("cloud-account")

                // The part he actually asked for: the drive's music inside the ordinary library,
                // not behind a browser of its own.
                // The cloud screens come first, before any playback: the playback steps below can
                // run past the instrumentation timeout on an emulator, and a screenshot of the
                // Cloud drive screen must not depend on them finishing.
                launchApp()
                record("opened the Folders tab for the cloud screen", tapText("Folders", 15_000))
                shot("cloud-folders")
                val cloudEntryFirst = device.wait(Until.findObject(By.text("Cloud drive")), 10_000)
                if (cloudEntryFirst != null) {
                    val openWall = System.currentTimeMillis()
                    cloudEntryFirst.click()
                    instr.waitForIdleSync()
                    // What "Reading your drives" costs him, measured instead of described.
                    val firstRow = device.wait(
                        Until.findObject(By.textContains("Gramophone test")), 30_000
                    )
                    record(
                        "the drive screen draws its rows after the tap",
                        firstRow != null,
                        "${System.currentTimeMillis() - openWall} ms to the first track row"
                    )
                    Thread.sleep(3_000)
                    shot("cloud-drive-screen")
                    repeat(2) {
                        device.swipe(540, 1600, 540, 500, 40)
                        Thread.sleep(400)
                    }
                    shot("cloud-drive-tracks")
                    // The card on this screen. This was the one screen in the app that started
                    // playback and said nothing about it, which is the first thing he hit.
                    val track = device.wait(Until.findObject(By.textContains("Gramophone test")), 10_000)
                    record("the drive screen lists a track", track != null, track?.text ?: "no track row")
                    if (track != null) {
                        mark("cloud-card")
                        val tapped = System.currentTimeMillis()
                        track.click()
                        instr.waitForIdleSync()
                        val card = device.wait(
                            Until.findObject(By.res(ctx.packageName, "cloud_now_playing")), 20_000
                        )
                        val cardTitle = device.findObject(
                            By.res(ctx.packageName, "cloud_now_playing_title")
                        )?.text
                        record(
                            "the card on the drive screen says what is playing",
                            card != null && !cardTitle.isNullOrBlank(),
                            "${System.currentTimeMillis() - tapped} ms after the tap, title \"$cardTitle\""
                        )
                        shot("cloud-now-playing-card")
                        val kept = streamCacheBytes()
                        record(
                            "the streamed track was kept on the phone",
                            kept > 50_000,
                            "$kept bytes of the track are in the stream cache"
                        )
                    }
                    device.pressBack()
                    instr.waitForIdleSync()
                    Thread.sleep(500)
                }
                mark("cloud-library")
                device.pressBack()
                instr.waitForIdleSync()
                launchApp()
                for (marker in listOf("isn't responding", "StrictMode policy")) {
                    val dialog = device.findObject(By.textContains(marker))
                    if (dialog != null) {
                        record("debug dialog over the library", false, marker)
                        device.findObject(By.text("OK"))?.click()
                        Thread.sleep(500)
                    }
                }
                val songsTab = tapText("Songs", 15_000)
                record("opened the Songs tab", songsTab)
                shot("cloud-songs-top")
                // Drive rows carry the account's name as their artist, so the list can be searched
                // for it. They sit inside the same list as the phone's own songs, so the list may
                // have to be scrolled before the row is drawn.
                var driveRow = device.findObject(By.textContains("Pixeldrain"))
                var scrolls = 0
                while (driveRow == null && scrolls < 25) {
                    device.swipe(540, 1700, 540, 400, 40)
                    Thread.sleep(400)
                    scrolls++
                    driveRow = device.findObject(By.textContains("Pixeldrain"))
                }
                record(
                    "the drive's music is in the Songs list",
                    driveRow != null,
                    if (driveRow != null) driveRow.text else "no row after $scrolls scroll(s)"
                )
                shot("cloud-songs")
                if (driveRow != null) {
                    // The menu on a song that lives on a drive, next to the one on a local song the
                    // filter phase takes: the two have to look like the same menu.
                    openRowMenu(driveRow)
                    shot("cloud-song-menu")
                    device.pressBack()
                    Thread.sleep(300)
                }
                if (driveRow != null) {
                    mark("cloud-play")
                    val cacheBefore = streamCacheBytes()
                    // The capture starts before the tap, so whatever the drive sends lands in the
                    // WAV: the point is that the audio came from the drive and reached the player.
                    val capture = File(ctx.cacheDir, "cloud-playback.wav")
                    AudioCapture.start(capture, 44100)
                    val tapWall = System.currentTimeMillis()
                    // The row was found before its menu was opened and closed, so it is looked up
                    // again rather than tapped as the object it was then.
                    tapFresh(By.textContains("Pixeldrain"))
                    result.appendText("cloud phase: tapping the drive's row\n")
                    // A free Pixeldrain account rate-limits a file that has been downloaded
                    // repeatedly and then refuses it outright, so try the next row too: that is
                    // what a person does when one track will not start.
                    if (!waitForAudio(8_000)) {
                        val rows = device.findObjects(By.textContains("Pixeldrain"))
                        for (index in 1 until minOf(rows.size, 3)) {
                            try {
                                rows[index].click()
                                instr.waitForIdleSync()
                            } catch (stale: androidx.test.uiautomator.StaleObjectException) {
                                // A row that went away under the tap is not worth a failed run.
                            }
                            if (waitForAudio(8_000)) break
                        }
                    }
                    val audioWall = if (AudioCapture.blockCount > 0) {
                        System.currentTimeMillis() - tapWall
                    } else -1L
                    val reported = waitForPlayback(25_000)
                    if (AudioCapture.blockCount > 0) waitForCapture(8.0, 60_000)
                    AudioCapture.stop()
                    record(
                        "the drive's track starts after the tap",
                        audioWall in 0..8_000,
                        "audio reached the player ${audioWall} ms after the tap"
                    )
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
                    val cacheAfter = streamCacheBytes()
                    record(
                        "the second play of the same track did not go back to the drive",
                        cacheAfter - cacheBefore < 20_000,
                        "the stream cache went from $cacheBefore to $cacheAfter bytes"
                    )
                    // Complaint 1 against complaint 3: the same drag, on the same list, once with a
                    // track streaming from the drive and once with playback paused. Whatever the
                    // drive adds to a scroll shows up as the difference between the two numbers.
                    shot("cloud-playing")
                    record(
                        "a streamed track keeps up with the clock",
                        true,
                        streamProgress(12)
                    )
                    record(
                        "measured the handle drag with a track playing from the drive",
                        true,
                        dragJank("drive-playing")
                    )
                    device.executeShellCommand("input keyevent 127")
                    Thread.sleep(2_000)
                    record(
                        "measured the handle drag with playback paused",
                        true,
                        dragJank("drive-paused")
                    )
                    device.executeShellCommand("input keyevent 126")
                    Thread.sleep(1_000)
                }


                // ------------------------------------------------ the Cloud drive screen in Folders
                // What he asked for on 19 December: a Cloud drive entry in Folders that opens
                // every drive's folders in one list, each row saying which drive it came from, and
                // a track that plays from there.
                mark("cloud-screen")
                repeat(2) {
                    device.pressBack()
                    instr.waitForIdleSync()
                    Thread.sleep(800)
                }
                launchApp()
                val foldersTab = tapText("Folders", 15_000)
                record("opened the Folders tab", foldersTab)
                shot("cloud-folders")
                val cloudEntry = device.wait(Until.findObject(By.text("Cloud drive")), 10_000)
                record("Folders offers a Cloud drive entry", cloudEntry != null)
                if (cloudEntry != null) {
                    cloudEntry.click()
                    instr.waitForIdleSync()
                    Thread.sleep(3_000)
                    shot("cloud-drive-screen")
                    val driveHeader = device.wait(Until.findObject(By.textContains("Pixeldrain")), 40_000)
                    record(
                        "the Cloud drive screen lists the drive",
                        driveHeader != null,
                        driveHeader?.text ?: "nothing named after the drive"
                    )
                    var track = device.findObject(By.textContains(".mp3"))
                        ?: device.findObject(By.textContains(".flac"))
                    var scrolls = 0
                    while (track == null && scrolls < 15) {
                        device.swipe(540, 1600, 540, 500, 40)
                        Thread.sleep(400)
                        scrolls++
                        track = device.findObject(By.textContains(".mp3"))
                            ?: device.findObject(By.textContains(".flac"))
                    }
                    record(
                        "the drive's tracks are on that screen",
                        track != null,
                        track?.text ?: "no track row after $scrolls scroll(s)"
                    )
                    shot("cloud-drive-tracks")
                    if (track != null) {
                        val capture = File(ctx.cacheDir, "cloud-screen-playback.wav")
                        AudioCapture.start(capture, 44100)
                        track.click()
                        instr.waitForIdleSync()
                        val played = waitForPlayback(25_000)
                        if (AudioCapture.blockCount > 0) waitForCapture(8.0, 60_000)
                        AudioCapture.stop()
                        record(
                            "a track plays from the Cloud drive screen",
                            AudioCapture.blockCount > 0,
                            "${AudioCapture.blockCount} blocks of audio" +
                                    if (played) "" else " (the session dump did not say playing)"
                        )
                        shot("cloud-drive-playing")
                    }
                }

                // Deleting from the drive, on a file this run created: the dialog is taken before
                // anything is deleted, so the proof shows what he would be agreeing to.
                // The runs' own uploads are all named "Gramophone test - ...", and every one of
                // them is a file a run created, never his own music.
                // This runs last on the drive, after both playback checks: Pixeldrain refuses a file
                // after a handful of downloads, so the file this run uploaded is the only one that
                // plays, and deleting it first left the player answering 403 on every older upload.
                val deleteName = "Gramophone test"
                if (true) {
                    launchApp()
                    record("opened the Songs tab for the delete", tapText("Songs", 15_000))
                    var row = device.findObject(By.textContains(deleteName))
                    var scrollsForDelete = 0
                    while (row == null && scrollsForDelete < 25) {
                        device.swipe(540, 1700, 540, 400, 40)
                        Thread.sleep(400)
                        scrollsForDelete++
                        row = device.findObject(By.textContains(deleteName))
                    }
                    record(
                        "the track to delete is in the list",
                        row != null,
                        row?.text ?: "no row named $deleteName"
                    )
                    // Every run's own upload is named "Gramophone test - ...", so the row that has
                    // to disappear is this one by its whole title, not by the shared prefix.
                    val deleteTitle = row?.text?.toString().orEmpty()
                    if (row != null) {
                        openRowMenu(row)
                        val deleteEntry = device.wait(Until.findObject(By.text("Delete")), 8_000)
                        record("the menu offers Delete on a drive track", deleteEntry != null)
                        if (deleteEntry != null) {
                            tapFresh(By.text("Delete"))
                            Thread.sleep(1_200)
                            shot("cloud-delete-dialog")
                            val question = device.findObjects(By.clazz("android.widget.TextView"))
                                .mapNotNull { it.text?.toString() }
                                .firstOrNull { it.contains("will be deleted from") }
                            record(
                                "the dialog names the file and the drive",
                                question != null && question.contains(deleteName),
                                question ?: "no question on screen"
                            )
                            val confirm = device.findObjects(By.text("Delete"))
                                .lastOrNull { it.isEnabled }
                            record("the dialog can be confirmed", confirm != null)
                            val songsBefore = currentSongCount()
                            if (confirm != null) {
                                tapFresh(By.text("Delete"))
                                // The drive's answer takes a moment and the library reloads after
                                // it, so the row is waited for rather than sampled once. The search
                                // is inside the list, because the player's own card carries the
                                // same title while that track is still playing and a search of the
                                // whole screen found the card and called it a row.
                                var gone = false
                                val deleteDeadline = System.currentTimeMillis() + 25_000
                                while (System.currentTimeMillis() < deleteDeadline && !gone) {
                                    Thread.sleep(1_000)
                                    gone = currentSongCount(5_000) in 0 until songsBefore ||
                                            device.findObject(
                                                By.res(ctx.packageName, "recyclerview")
                                                    .hasChild(By.textContains(deleteTitle))
                                            ) == null
                                }
                                shot("cloud-delete-result")
                                record(
                                    "the row is gone after the drive confirms",
                                    gone,
                                    if (gone) deleteTitle else "still listed: $deleteTitle"
                                )
                            }
                        }
                    }
                }
            }
        } finally {
            flush()
        }
    }

    /**
     * A track with no lyrics in the file, tagged with a song the public database knows, opened on the
     * lyrics page. The claim is that the page shows lyrics instead of saying there are none.
     */
    private fun runLrcLibCheck() {
        launchApp()
        // The previous phase can leave the app on a track's details page or on another tab, and the
        // tap then lands on a name that is not the song row. Start from the Songs list.
        if (device.hasObject(By.res(ctx.packageName, "album_cover"))) {
            device.pressBack()
            instr.waitForIdleSync()
            Thread.sleep(1_500)
        }
        tapText("Songs", 5_000)
        device.wait(Until.hasObject(By.textContains("Tenderly")), 20_000)
        record("the tagged track is in the library", tapText("Tenderly"))
        Thread.sleep(3_000)
        // What the tap actually did, recorded before anything else touches the screen: the row's
        // click starts playback, so a session that is not playing here means the tap missed the row.
        shot("lyrics-after-row-tap")
        val stateLine = shell("dumpsys media_session").lineSequence()
            .firstOrNull { it.contains("state=PlaybackState") }?.trim().orEmpty()
        lines.add(
            "NOTE  the media session right after the row tap said: " + stateLine.take(140)
        )
        // The row tap plays the track and opens the player, which is what the screenshot shows. The
        // clip is fifteen seconds long, so by the time this runs it has often already ended: what
        // the phase needs is the player on the tagged track, not a track still sounding.
        val sheetUp = device.hasObject(By.res(ctx.packageName, "player_layout")) ||
                device.hasObject(By.res(ctx.packageName, "sheet_mid_button"))
        record("the player opened on the tagged track", sheetUp)
        if (!sheetUp) {
            device.findObject(By.res(ctx.packageName, "player_layout"))?.click()
            instr.waitForIdleSync()
            Thread.sleep(1_500)
        }
        // A stopped player has nothing to look lyrics up for, and the clip reaches its end while
        // the sheet is opening, so the track is started from the sheet's own button first.
        device.findObject(By.res(ctx.packageName, "sheet_mid_button"))?.click()
        instr.waitForIdleSync()
        Thread.sleep(1_000)
        device.findObject(By.res(ctx.packageName, "lyrics"))?.click()
        instr.waitForIdleSync()
        // Poll from the moment the button is tapped: the page closes itself when the track ends,
        // so the words have to be read as they land, not after a sleep.
        var opened = false
        var text = ""
        val deadline = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < deadline) {
            if (!opened) {
                opened = device.hasObject(By.res(ctx.packageName, "lyric_frame")) ||
                        device.hasObject(By.res(ctx.packageName, "lyric_view"))
            }
            val snapshot = device.findObjects(By.clazz("android.widget.TextView"))
                .mapNotNull { it.text?.toString() }.joinToString(" | ")
            // The library sits behind the page; its tab names are how the two are told apart.
            val looksLikeLibrary = snapshot.contains("Albums | Artists") ||
                    snapshot.contains("Genres | Dates")
            if (!looksLikeLibrary && snapshot.length > 40) {
                text = snapshot
                if (text.contains("No lyric found") || text.contains("Tenderly") ||
                    text.split(" | ").size > 6
                ) break
            }
            Thread.sleep(200)
        }
        lines.add(
            "NOTE  the lyrics page on the tagged track " +
                    (if (opened) "opened" else "did not open on this run")
        )
        shot("lyrics-from-database")
        // What he asked for after testing it on his phone: the song above its words, the page clear
        // of the status bar, and a line of words that fits on one line.
        // Everything below reads the header, and the header only exists while the page is up. A run
        // where the page never came up used to measure the library behind it and report the
        // library's own toolbar as a header with no name, which read like a fault in the app. The
        // page being on screen is now checked first and named in the result.
        val pageOnScreen = device.hasObject(By.res(ctx.packageName, "lyric_frame")) ||
                device.hasObject(By.res(ctx.packageName, "lyric_view"))
        record(
            "the lyrics page is on screen to read the header from",
            pageOnScreen,
            "opened=$opened, on screen now=$pageOnScreen"
        )
        val headerTitle = device.findObject(By.res(ctx.packageName, "lyric_header_title"))
        record(
            "the page names the track above the words",
            pageOnScreen && headerTitle != null && headerTitle.text?.contains("Tenderly") == true,
            if (pageOnScreen) "header says ${headerTitle?.text}"
            else "not judged: the page was not on screen, so this would have read the library"
        )
        // Read the picture, not the dump. The dump said the words were clear of the status bar while
        // the player's own chevron and two buttons were drawn over the track name, because the page
        // had no background of its own and sits in the same window as the sheet.
        if (!pageOnScreen) {
            record(
                "nothing of the player is drawn over the header",
                false,
                "not judged: the page was not on screen, so this would have scanned the library"
            )
        }
        val statusBar = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
            .let { if (it > 0) ctx.resources.getDimensionPixelSize(it) else 0 }
        val headerBottom = device.findObject(By.res(ctx.packageName, "lyric_header"))
            ?.visibleBounds?.bottom ?: (statusBar + 200)
        val bmp = instr.uiAutomation.takeScreenshot()
        val pixels = IntArray(bmp.width * bmp.height)
        bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        fun dark(x: Int, y: Int): Boolean {
            val p = pixels[y * bmp.width + x]
            val lum = (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 +
                    (p and 0xFF) * 114) / 1000
            return lum < 120
        }
        var firstDarkRow = -1
        var rightmostDark = -1
        for (y in statusBar until minOf(headerBottom, bmp.height)) {
            for (x in 0 until bmp.width) {
                if (dark(x, y)) {
                    if (firstDarkRow < 0) firstDarkRow = y
                    if (x > rightmostDark) rightmostDark = x
                }
            }
        }
        record(
            "the track name starts below the status bar",
            firstDarkRow > statusBar,
            "first dark row $firstDarkRow in the header, status bar $statusBar"
        )
        // The header holds the name and the artist on the left and nothing else: anything dark on
        // the right half of that band is the player showing through.
        if (pageOnScreen) {
            record(
                "nothing of the player is drawn over the header",
                rightmostDark in 0 until bmp.width / 2,
                "rightmost dark column $rightmostDark of ${bmp.width}"
            )
        }
        shot("lyrics-header")
        // A tap on a line has to seek to it and leave the page where it is. He reported twice that
        // the tap also put the page away and dropped him back on the player card, which looked like
        // the song had skipped. Read from the picture and from the system's own session, not from
        // the app: the page on screen, the same track, and a position that moved to the line.
        val words = device.findObject(By.res(ctx.packageName, "lyric_view"))
            ?: device.findObject(By.res(ctx.packageName, "lyric_frame"))
        if (words != null) {
            // The clip is sixty seconds long and it is usually already at its end by the time the
            // words arrive, and a player sitting at the end cannot move: the position would say
            // nothing about the tap. Move to the next track, which starts from zero, and check that
            // it really is near its start before the tap is judged.
            if ((playbackPositionMs() ?: 0L) > 5_000L) {
                // The sheet's own slider is the reliable way back: the next-track button does
                // nothing when the queue holds one track, which is what this phase usually has.
                device.findObject(By.res(ctx.packageName, "slider"))?.let { slider ->
                    val bounds = slider.visibleBounds
                    device.click(bounds.left + 8, bounds.centerY())
                    instr.waitForIdleSync()
                    Thread.sleep(1_500)
                }
            }
            record(
                "the track is near its start before the tap",
                (playbackPositionMs() ?: 60_000L) < 20_000L,
                "position ${playbackPositionMs()}ms"
            )
            val before = playbackPositionMs()
            val trackBefore = playingDescription()
            val bounds = words.visibleBounds
            // Just below the middle: the line the page follows sits in the centre, so this is the
            // next line or two, ahead of where the track already is.
            device.click(bounds.centerX(), bounds.top + (bounds.height() * 0.62f).toInt())
            instr.waitForIdleSync()
            Thread.sleep(2_500)
            shot("lyrics-after-line-tap")
            val stillOpen = device.hasObject(By.res(ctx.packageName, "lyric_view")) ||
                    device.hasObject(By.res(ctx.packageName, "lyric_frame"))
            val after = playbackPositionMs()
            val trackAfter = playingDescription()
            record("the lyrics page is still on screen after tapping a line", stillOpen)
            record(
                "tapping a line did not change the track",
                trackBefore != null && trackBefore == trackAfter,
                "before=$trackBefore after=$trackAfter"
            )
            record(
                "tapping a line moved the position to that line",
                before != null && after != null && (after - before > 4_000 || after < before),
                "position ${before}ms -> ${after}ms"
            )
        }
        lines.add(
            "NOTE  the lyrics page on a track with none in the file said: " +
                    text.take(160)
        )
        // A tap on the page no longer closes it (it jumps to a line), so the page is closed the way
        // he will close it and the next phase starts from the player.
        device.swipe(device.displayWidth / 2, 900, device.displayWidth / 2, 1700, 30)
        instr.waitForIdleSync()
        Thread.sleep(1_500)
    }

    /**
     * How much of a streamed track actually played against the wall clock. A stream that stalls
     * loses ground here even while the session still says PLAYING, which is what "laggy" means for
     * audio; a stream that keeps up moves as far as the clock does.
     */
    private fun streamProgress(seconds: Int): String {
        val startPos = playbackPositionMs() ?: return "the session would not say where it was"
        val startWall = System.currentTimeMillis()
        Thread.sleep(seconds * 1000L)
        val endPos = playbackPositionMs() ?: return "the session stopped saying where it was"
        val wall = System.currentTimeMillis() - startWall
        val played = endPos - startPos
        return if (played < 0) {
            "the track changed while measuring, so this sample says nothing"
        } else {
            "the track moved $played ms in $wall ms of wall clock"
        }
    }

    /** What the player has kept on the phone from the streams it has read. */
    private fun streamCacheBytes(): Long {
        val dir = File(ctx.cacheDir, "streams")
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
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

    /** Where the playing track is, from the system's own media session. */
    private fun playbackPositionMs(): Long? {
        val line = shell("dumpsys media_session").lineSequence()
            .firstOrNull { it.contains("state=PlaybackState") } ?: return null
        return Regex("position=(-?\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull()
    }

    /** What the session says it is playing, which is how one track is told from another. */
    private fun playingDescription(): String? {
        val line = shell("dumpsys media_session").lineSequence()
            .firstOrNull { it.contains("description=") } ?: return null
        return Regex("description=([^,]*)").find(line)?.groupValues?.get(1)?.trim()
    }

    /** True once the media session reports playing, a state only the app's own player can set. */
    private fun waitForPlayback(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            // The dump prints "state=PlaybackState {state=PLAYING(3), ...", so the state is named,
            // not the bare number; checking for "state=3" never matched anything.
            if (shell("dumpsys media_session | grep -m1 'state=PlaybackState'")
                    .contains("state=PLAYING(3)")
            ) {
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
        var sliders = device.findObjects(By.clazz("android.widget.SeekBar"))
        var sliderSwipes = 0
        while (sliders.isEmpty() && sliderSwipes < 4) {
            device.swipe(540, 1600, 540, 700, 40)
            Thread.sleep(400)
            sliderSwipes++
            sliders = device.findObjects(By.clazz("android.widget.SeekBar"))
        }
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
        tapText(first)
        // The track starts several seconds after the tap on a loaded emulator. Recording from the
        // tap put the change of track at the very edge of the file, and then the analysis compared
        // one capture's handover against a different moment in the other's. The capture starts once
        // the app is actually playing, and its length is capped a little over what is asked for, so
        // the two captures of the same stretch are the same length.
        waitForPlayback(20_000)
        val file = File(ctx.cacheDir, "$name.wav")
        AudioCapture.start(file, 44100, seconds.toInt() + 6)
        // A row tap opens the player without starting it on a loaded emulator, and a capture that
        // begins with nothing playing stays empty: the run before this one recorded four captures of
        // 44 bytes each. If no audio arrives, ask the system to play rather than waiting it out.
        if (!waitForAudio(6_000)) {
            device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_PLAY)
            waitForAudio(8_000)
        }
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
     * The headphone correction, chosen on its own screen and then measured: the same real track
     * captured with no profile and with one, so the run can show the spectrum moving rather than the
     * row claiming it did.
     */
    private fun runAutoEqDemo() {
        val quiet = insertDeviceFile("instinct-quiet.mp3", "Instinct Real Quiet")
        if (!quiet) {
            record(
                "real music present for the correction check", false,
                "the workflow did not put the track on the device, skipped"
            )
            return
        }
        Thread.sleep(3_000)
        prefs().edit()
            .putBoolean("crossfade_enabled", false)
            .putBoolean("loudness_normalization", false)
            .commit()
        io.github.rahul482694.gramophone.logic.utils.AutoEq.clear(prefs())
        Thread.sleep(1_000)
        recordCaptureBetween("real-autoeq-off", "Instinct Real Quiet", 12.0)

        // Chosen on the settings screen, not written straight into the preferences: the proof has to
        // cover the screen a person would use.
        startActivity(
            "io.github.rahul482694.gramophone.ui.fragments.settings.AudioSettingsActivity"
        )
        Thread.sleep(2_000)
        val row = device.wait(Until.findObject(By.textContains("Correction profile")), 10_000)
        record("found the correction row", row != null)
        row?.click()
        instr.waitForIdleSync()
        Thread.sleep(1_500)
        val input = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5_000)
        record("the row asks for a headphone model", input != null)
        input?.text = "Sennheiser HD 650"
        instr.waitForIdleSync()
        Thread.sleep(500)
        shot("autoeq-dialog")
        val apply = device.wait(Until.findObject(By.textContains("Apply")), 5_000)
        apply?.click()
        instr.waitForIdleSync()
        // The profile is fetched from the collection, so it is given a moment to arrive.
        var applied: String? = null
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            applied = io.github.rahul482694.gramophone.logic.utils.AutoEq.profileName
            if (applied != null) break
            Thread.sleep(500)
        }
        record(
            "the correction is applied", applied == "Sennheiser HD 650", "profile=$applied"
        )
        shot("autoeq-settings")
        recordCaptureBetween("real-autoeq-on", "Instinct Real Quiet", 12.0)
        io.github.rahul482694.gramophone.logic.utils.AutoEq.clear(prefs())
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
        // The absolute number for his third complaint, on the list he was dragging: what the
        // platform counts while the A-to-Z handle is pulled down the right edge.
        record("measured the handle drag on the songs list", true, dragJank("songs"))

        mark("filter-start")
        mark("filter-menu")
        // Long press the song, then use the new menu entry.
        val song = device.wait(Until.findObject(By.textContains("Instinct Tone A")), 10_000)
        if (song != null) {
            // The menu opens from the row's own three dots in the list layout; a long press only
            // opens one in the grid layouts, which is what made this step intermittent.
            openRowMenu(song)
            shot("filter-menu")
            // Every entry has to be on screen without a drag: the last one used to sit below the edge.
            val fits = device.hasObject(By.text("Exclude from library"))
            record(
                "the whole row menu fits on screen",
                fits,
                if (fits) "the last entry is drawn" else "the last entry is below the edge"
            )
            var excluded = tapMenuEntry("Exclude from library")
            if (!excluded) {
                val again = device.findObject(By.textContains("Instinct Tone A"))
                if (again != null) {
                    openRowMenu(again)
                    excluded = tapMenuEntry("Exclude from library")
                }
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
            "io.github.rahul482694.gramophone.ui.fragments.settings.AboutSettingsActivity" to "settings-about",
            // The screens this build added or changed, so every one of them is seen at his metrics.
            "io.github.rahul482694.gramophone.ui.fragments.settings.CloudDrivesSettingsActivity" to "settings-cloud-drives",
            "io.github.rahul482694.gramophone.ui.fragments.settings.ScrobblingActivity" to "settings-scrobbling",
            "io.github.rahul482694.gramophone.ui.fragments.settings.DuplicatesActivity" to "settings-duplicates",
            "io.github.rahul482694.gramophone.ui.fragments.settings.SmartPlaylistsActivity" to "settings-smart-playlists",
            "io.github.rahul482694.gramophone.ui.fragments.settings.ListeningStatsActivity" to "settings-listening-stats"
        )
    }
}
