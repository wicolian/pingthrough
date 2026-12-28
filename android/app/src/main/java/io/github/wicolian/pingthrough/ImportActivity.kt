package io.github.wicolian.pingthrough

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Brings accounts from an authenticator app to the person's own server: chosen or shared pictures of its QR codes,
 * the camera, a pasted picture, or an otpauth link. The codes are read on the phone and sent at once,
 * except from a link: any web page or app can open one, so that needs a tap.
 */
class ImportActivity : Activity() {
    private lateinit var work: Work

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setPage()
        @Suppress("DEPRECATION") // the only way to keep secrets in memory, and not in a Bundle, when the screen turns
        val old = lastNonConfigurationInstance as Work?
        work = old ?: Work(applicationContext)
        work.screen = this
        if (old == null && savedInstanceState == null) takeIntent(intent)
        draw()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeIntent(intent)
    }

    @Deprecated("See onCreate")
    override fun onRetainNonConfigurationInstance(): Any = work

    override fun onResume() {
        super.onResume()
        draw()
    }

    override fun onDestroy() {
        if (work.screen === this) work.screen = null
        super.onDestroy()
    }

    /** Only now may the app look at what kind of thing was copied. */
    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused && work.step == Step.START) draw()
    }

    private fun takeIntent(intent: Intent) {
        when (intent.action) {
            Intent.ACTION_VIEW -> work.ask(intent.dataString.orEmpty())
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> work.read(picturesOf(intent))
        }
    }

    @Suppress("DEPRECATION") // the new names need Android 13
    private fun picturesOf(intent: Intent): List<Uri> {
        val one = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        val shared = if (intent.action == Intent.ACTION_SEND) listOfNotNull(one) else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        return shared.ifEmpty { clipOf(intent) }
    }

    private fun clipOf(intent: Intent) = intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }.orEmpty()

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        when (code) {
            CHOOSE -> if (result == RESULT_OK && data != null) work.read(clipOf(data).ifEmpty { listOfNotNull(data.data) })
            SCAN -> ScanActivity.take().let { if (it.isNotEmpty()) work.take(it) }
            DELETE -> if (result == RESULT_OK) { work.deleted = true; draw() }
        }
    }

    // ---- ways in

    private fun choose() {
        val type = "image/*"
        val picker = if (Build.VERSION.SDK_INT >= 33) {
            Intent(MediaStore.ACTION_PICK_IMAGES).setType(type)
                .putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, minOf(20, MediaStore.getPickImagesMaxLimit()))
        } else null
        val files = Intent(Intent.ACTION_OPEN_DOCUMENT).setType(type).addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        for (intent in listOfNotNull(picker, files)) try {
            @Suppress("DEPRECATION")
            return startActivityForResult(intent, CHOOSE)
        } catch (e: android.content.ActivityNotFoundException) {
            continue
        }
    }

    @Suppress("DEPRECATION")
    private fun scan() = startActivityForResult(ScanActivity.intent(this, accounts = true), SCAN)

    private fun canPaste(): Boolean {
        val kind = getSystemService(ClipboardManager::class.java).primaryClipDescription ?: return false
        return kind.hasMimeType("image/*")
    }

    private fun paste() {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip ?: return
        work.read((0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri })
    }

    // ---- the screen

    fun draw() {
        val name = Store(this).link?.name.orEmpty()
        val asked = work.asked
        findViewById<View>(R.id.main).filterTouchesWhenObscured = asked != null // another app could lie over the question
        show(
            if (asked != null) askPage(asked, name) else when (work.step) {
                Step.START -> startPage()
                Step.READING -> waitPage(getString(R.string.import_reading))
                Step.SENDING -> waitPage(getString(R.string.import_sending, name))
                Step.NONE_FOUND -> startPage(none = true)
                Step.UNPAIRED -> Page(
                    picture = Picture.EMPTY,
                    title = getString(R.string.import_unpaired),
                    text = getString(R.string.import_unpaired_text),
                    main = Act(getString(R.string.connect)) { startActivity(Intent(this, MainActivity::class.java)); finish() },
                    back = ::finish,
                )
                Step.PAUSED -> Page(
                    picture = Picture.PAUSED,
                    title = getString(R.string.home_paused),
                    text = getString(R.string.import_paused_text),
                    main = Act(getString(R.string.resume)) { ForwardService.setPaused(this, false); work.send() },
                    other = Act(getString(R.string.cancel)) { finish() },
                )
                Step.NOT_SENT -> Page(
                    picture = Picture.MANY,
                    title = getString(R.string.import_not_sent),
                    problem = work.problem,
                    main = Act(getString(R.string.try_again)) { work.send() },
                    other = Act(getString(R.string.cancel)) { finish() },
                )
                Step.DONE -> donePage(name)
            },
        )
    }

    private fun startPage(none: Boolean = false) = Page(
        picture = Picture.MANY,
        title = getString(if (none) R.string.import_none else R.string.import_title),
        text = getString(if (none) R.string.import_none_text else R.string.import_text),
        hint = getString(R.string.import_blocked),
        shots = true,
        main = Act(getString(R.string.import_choose)) { choose() },
        other = Act(getString(R.string.use_camera)) { scan() },
        extra = if (canPaste()) Act(getString(R.string.import_paste)) { paste() } else null,
        back = ::finish,
    )

    /** A link of another app. Nothing in it goes anywhere before the tap. */
    private fun askPage(code: Authenticator, server: String) = Page(
        picture = Picture.GATE,
        title = if (code.names.size == 1) getString(R.string.import_ask_one, plain(code.names[0], 60)) else getString(R.string.import_ask, code.names.size),
        titleSize = 34f,
        text = getString(R.string.import_ask_text, server),
        main = Act(getString(R.string.import_ask_add, server)) { work.agree() },
        other = Act(getString(R.string.cancel)) { finish() },
        sheet = if (code.names.size + code.held.size == 1) null else { list ->
            for (account in code.names.take(100)) row(list, symbol(R.drawable.ic_key), plain(account, 60), getString(R.string.account_waits))
            for (account in code.held.take(100)) accountRow(list, plain(account, 60), "held-back")
        },
        lowSheet = true,
    )

    private fun waitPage(title: String) = Page(picture = Picture.MANY, title = title)

    private fun donePage(name: String): Page {
        val added = work.results.values.count { it == "added" }
        val missing = work.expected() - work.got()
        val again = getString(R.string.import_in_text, name)
        // The same picture can come twice, shared from the photo app and picked here. It is one to delete.
        val count = work.pictures.distinctBy { mediaUri(it) ?: it }.size
        val list = { sheet: ViewGroup -> for ((account, result) in work.results) accountRow(sheet, account, result) }
        // First the rest of the export, then the pictures: they are still needed if one has to be read again.
        if (missing > 0) return Page(
            picture = Picture.MANY,
            title = getString(R.string.import_part, work.got(), work.expected()),
            titleSize = 34f,
            text = resources.getQuantityString(R.plurals.import_part_text, missing, missing),
            main = Act(getString(if (count > 0) R.string.import_choose else R.string.use_camera)) { if (count > 0) choose() else scan() },
            other = Act(getString(R.string.done)) { work.enough = true; draw() },
            extra = if (count > 0) Act(getString(R.string.use_camera)) { scan() } else null,
            sheet = list,
            lowSheet = true,
        )
        val canDelete = Build.VERSION.SDK_INT >= 30 && count > 0 && work.pictures.all { mediaUri(it) != null }
        val pictures = when {
            count == 0 -> null
            work.deleted -> resources.getQuantityString(R.plurals.import_deleted, count)
            canDelete -> resources.getQuantityString(R.plurals.import_delete_text, count, count)
            else -> resources.getQuantityString(R.plurals.import_delete_self, count, count)
        }
        val offer = canDelete && !work.deleted
        return Page(
            picture = Picture.IN,
            title = if (added > 0) resources.getQuantityString(R.plurals.import_in, added) else getString(R.string.import_nothing),
            titleSize = if (added > 0) 30f else 34f,
            huge = added.toString().takeIf { added > 0 },
            hugeSize = 132,
            text = bold(listOfNotNull(again.takeIf { added > 0 }, pictures).joinToString(" ").ifEmpty { again }, name),
            main = if (offer) Act(resources.getQuantityString(R.plurals.import_delete, count, count)) { delete() } else Act(getString(R.string.done)) { finish() },
            other = if (offer) Act(resources.getQuantityString(R.plurals.import_keep, count)) { finish() } else null,
            sheet = list,
            lowSheet = true,
        )
    }

    private fun accountRow(list: ViewGroup, account: String, result: String) {
        val held = result == "held-back"
        val text = getString(
            when (result) {
                "added" -> R.string.account_added
                "already here" -> R.string.account_already
                "held-back" -> R.string.account_held
                "not supported" -> R.string.account_unsupported
                "another one with this name is here" -> R.string.account_same_name
                else -> R.string.account_other
            },
        )
        row(list, symbol(if (held) R.drawable.ic_lock else R.drawable.ic_key), account, text)
    }

    // ---- the pictures hold the secrets, so offer to delete them

    /** Android shows the pictures and asks the person itself. */
    private fun delete() {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val question = MediaStore.createDeleteRequest(contentResolver, work.pictures.mapNotNull(::mediaUri).distinct())
            startIntentSenderForResult(question.intentSender, DELETE, null, 0, 0, 0)
        } catch (e: Exception) { // gone already, or a picture this phone does not let go of
            work.cannotDelete = true
            draw()
        }
    }

    /** The picture in the phone's own collection, or null if the other app does not say which one it is. */
    private fun mediaUri(picture: Uri): Uri? {
        if (work.cannotDelete) return null
        val path = picture.pathSegments
        val id = picture.lastPathSegment?.toLongOrNull() ?: return documentUri(picture)
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return when {
            picture.authority != MediaStore.AUTHORITY -> documentUri(picture)
            // The photo picker: picker/USER/PROVIDER/media/ID. The ID is a picture of this phone only for its own provider.
            path.firstOrNull().orEmpty().startsWith("picker") ->
                if (path.any { it.startsWith("com.") && it.endsWith(".providers.media.photopicker") }) images.buildUpon().appendPath("$id").build() else null
            path.size == 4 && path[1] == "images" -> images.buildUpon().appendPath("$id").build()
            else -> null
        }
    }

    private fun documentUri(picture: Uri): Uri? =
        if (Build.VERSION.SDK_INT >= 29) runCatching { MediaStore.getMediaUri(this, picture) }.getOrNull() else null

    enum class Step { START, READING, SENDING, NONE_FOUND, UNPAIRED, PAUSED, NOT_SENT, DONE }

    /**
     * What is going on, kept when the screen turns. The links hold secrets: they are here, in memory, only until the
     * server has them.
     */
    private class Work(private val app: Context) {
        var screen: ImportActivity? = null
        var step = Step.START

        /** From a link that another app opened. It waits here, apart from what the person chose, until the tap. */
        var asked: Authenticator? = null
        var problem = ""
        val pictures = ArrayList<Uri>()
        val results = LinkedHashMap<String, String>()
        var deleted = false
        var cannotDelete = false

        /** The person does not want to add the missing codes. */
        var enough = false
        private val links = LinkedHashSet<String>()
        private val batches = HashMap<Long, Pair<Int, MutableSet<Int>>>()
        private val main = Handler(Looper.getMainLooper())

        fun got() = batches.values.sumOf { it.second.size }
        fun expected() = if (enough) got() else batches.values.sumOf { it.first }

        private fun go(next: Step) {
            step = next
            screen?.draw()
        }

        fun read(from: List<Uri>) {
            if (from.isEmpty()) return go(Step.NONE_FOUND)
            go(Step.READING)
            thread {
                val texts = from.associateWith { Qr.read(app, it).filter { text -> Authenticator.read(text) != null } }
                main.post {
                    pictures += texts.filterValues { it.isNotEmpty() }.keys.filter { it !in pictures }
                    take(texts.values.flatten())
                }
            }
        }

        fun ask(link: String) {
            val code = Authenticator.read(link) ?: return go(Step.NONE_FOUND)
            if (Store(app).link == null) return go(Step.UNPAIRED)
            asked = code.takeIf { it.uri != null } ?: return add(listOf(code)) // only money or ID: nothing in it is sent
            screen?.draw()
        }

        fun agree() {
            val code = asked ?: return
            asked = null
            add(listOf(code))
        }

        fun take(texts: List<String>) = add(texts.mapNotNull(Authenticator::read))

        private fun add(codes: List<Authenticator>) {
            if (codes.isEmpty()) return go(if (results.isEmpty()) Step.NONE_FOUND else Step.DONE)
            for (code in codes) {
                code.uri?.let { links += it }
                for (name in code.held) results[name] = "held-back"
                if (code.size > 1) batches.getOrPut(code.batch) { code.size to HashSet() }.second += code.index
            }
            enough = false
            send()
        }

        /** While the app is paused, or without a server, nothing leaves the phone. */
        private fun mayNotSend(store: Store) = when {
            store.link == null -> Step.UNPAIRED
            store.paused -> Step.PAUSED
            else -> null
        }

        fun send() {
            val store = Store(app)
            mayNotSend(store)?.let {
                if (it == Step.UNPAIRED) links.clear()
                return go(it)
            }
            val link = store.link ?: return
            if (links.isEmpty()) return go(Step.DONE)
            go(Step.SENDING)
            thread {
                var stopped: Step? = null
                val told = LinkedHashMap<String, String>()
                val sent = ArrayList<String>()
                for (part in links.toList().chunked(20)) { // the server takes 50 at once
                    stopped = mayNotSend(store) ?: try {
                        val answer = Server.addAccounts(link, part)
                        val accounts = answer.body.optJSONObject("accounts")
                        problem = when {
                            answer.status == 200 && accounts != null -> {
                                for (name in accounts.keys()) told[name] = accounts.optString(name)
                                sent += part
                                ""
                            }
                            answer.status == 403 -> app.getString(R.string.link_removed, link.host)
                            answer.status == 404 -> app.getString(R.string.import_old_server, link.name)
                            else -> app.getString(R.string.import_refused, link.name, answer.status)
                        }
                        Step.NOT_SENT.takeIf { problem.isNotEmpty() }
                    } catch (e: IOException) {
                        problem = app.getString(R.string.unreachable, link.host)
                        Step.NOT_SENT
                    }
                    if (stopped != null) break
                }
                main.post {
                    links -= sent.toSet()
                    // The same export sent again answers "already here". What was added a moment ago stays "added".
                    for ((name, result) in told) if (results[name] != "added") results[name] = result
                    if (stopped == null) screen?.window?.decorView?.performHapticFeedback(
                        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY,
                    )
                    go(stopped ?: Step.DONE)
                }
            }
        }
    }

    private companion object {
        const val CHOOSE = 1
        const val SCAN = 2
        const val DELETE = 3
    }
}
