package com.pixitse.launcher

import android.app.Activity
import android.app.WallpaperManager
import android.app.AlertDialog
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.text.InputType
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.BaseInputConnection
import android.view.KeyEvent
import android.widget.EditText
import android.widget.OverScroller
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

data class LauncherApp(val pkg: String, val label: String, val icon: Bitmap)

data class HomeTile(
    val id: String,
    val page: Int,
    val col: Int,
    val row: Int,
    val pkg: String,
    var label: String,
    val folder: MutableList<Pair<String, String>> = mutableListOf(),
    var folderMode: Int = 0
)

class MainActivity : Activity() {
    private lateinit var view: PixitCanvasView
    private var selectedWallpaperUri: android.net.Uri? = null
    private var packageReceiverRegistered = false

    private val packageChangeReceiver =
        object : android.content.BroadcastReceiver() {
            override fun onReceive(
                context: android.content.Context?,
                intent: android.content.Intent?
            ) {
                if (::view.isInitialized) {
                    val action = intent?.action
                    val pkg = intent?.data?.schemeSpecificPart
                    if (action == Intent.ACTION_PACKAGE_REMOVED &&
                        intent?.getBooleanExtra(Intent.EXTRA_REPLACING, false) == true) return
                    if (action == Intent.ACTION_PACKAGE_REMOVED &&
                        intent?.getBooleanExtra(Intent.EXTRA_REPLACING, false) != true &&
                        !pkg.isNullOrBlank()) {
                        view.removePackageFromHome(pkg)
                    }
                    view.refreshApps()
                }
            }
        }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedWallpaperUri = getSharedPreferences(
            "pixit_wallpaper",
            MODE_PRIVATE
        ).getString("selected_uri", null)?.let {
            android.net.Uri.parse(it)
        }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        view = PixitCanvasView(this)
        view.setBackgroundColor(Color.TRANSPARENT)
        setContentView(view)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) { view.handleBack() }
        }

        val packageFilter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_PACKAGE_ADDED)
            addAction(android.content.Intent.ACTION_PACKAGE_REMOVED)
            addAction(android.content.Intent.ACTION_PACKAGE_CHANGED)
            addAction(android.content.Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }

        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(
                packageChangeReceiver,
                packageFilter,
                android.content.Context.RECEIVER_EXPORTED
            )
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(packageChangeReceiver, packageFilter)
        }
        packageReceiverRegistered = true
    }
    private fun setCustomisationBlur(enabled: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val params = window.attributes
            params.blurBehindRadius =
                if (enabled) (80f * resources.displayMetrics.density).toInt() else 0
            window.attributes = params
            if (enabled) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        }
    }

    private fun openPhotoPicker() {
        val picker = if (android.os.Build.VERSION.SDK_INT >= 33) {
            Intent(android.provider.MediaStore.ACTION_PICK_IMAGES)
        } else {
            Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
        }
        picker.type = "image/*"
        runCatching { startActivityForResult(picker, 7420) }.onFailure {
            Toast.makeText(this, "No photo picker found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openWallpaperPicker() {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        startActivityForResult(picker, 7314)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == 7420) {
            val picked = data?.data
            if (resultCode == RESULT_OK && picked != null) view.photoPicked(picked)
            return
        }

        if (requestCode == 7501 || requestCode == 7502) {
            val file = data?.data
            if (resultCode == RESULT_OK && file != null) {
                if (requestCode == 7501) writeBackup(file) else readBackup(file)
            }
            return
        }

        if (requestCode == 7314 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return

            try {
                val requiredFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                var persisted = false
                if ((data.flags and requiredFlags) == requiredFlags) {
                    persisted = runCatching {
                        contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                        true
                    }.getOrElse { error ->
                        android.util.Log.w(
                            "PIXIT-SE",
                            "Could not persist wallpaper URI permission",
                            error
                        )
                        false
                    }
                }

                Thread {
                    val result = runCatching {
                        contentResolver.openInputStream(uri)?.use { stream ->
                            WallpaperManager.getInstance(this).setStream(stream)
                        } ?: throw IllegalStateException("Unable to open selected image")
                    }
                    runOnUiThread {
                        result.onSuccess { wallpaperApplied(uri, persisted) }
                            .onFailure { Toast.makeText(this, "Could not apply wallpaper: ${it.message}", Toast.LENGTH_LONG).show() }
                    }
                }.start()
            } catch (e: Exception) {
                Toast.makeText(this, "Could not apply wallpaper: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun wallpaperApplied(uri: android.net.Uri, persisted: Boolean) {
                val previousUri = selectedWallpaperUri
                selectedWallpaperUri = if (persisted) uri else null
                getSharedPreferences("pixit_wallpaper", MODE_PRIVATE)
                    .edit()
                    .apply {
                        if (persisted) putString("selected_uri", uri.toString())
                        else remove("selected_uri")
                    }
                    .apply()
                if (previousUri != null && previousUri != uri) {
                    runCatching {
                        contentResolver.releasePersistableUriPermission(
                            previousUri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                }

                Toast.makeText(this, "Wallpaper applied", Toast.LENGTH_SHORT).show()
    }

    private fun pickBackupFile(save: Boolean) {
        val intent = Intent(if (save) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_TITLE, "pixit-layout.json")
        runCatching { startActivityForResult(intent, if (save) 7501 else 7502) }
            .onFailure { Toast.makeText(this, "No file picker found", Toast.LENGTH_SHORT).show() }
    }

    private fun writeBackup(file: android.net.Uri) {
        val json = org.json.JSONObject()
        for ((key, value) in getSharedPreferences("pixit_se_prefs", MODE_PRIVATE).all) {
            val type = when (value) { is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is Set<*> -> "set"; else -> "s" }
            val stored = if (value is Set<*>) org.json.JSONArray(value.toList()) else value
            json.put(key, org.json.JSONObject().put("t", type).put("v", stored))
        }
        val ok = runCatching {
            contentResolver.openOutputStream(file, "wt")!!.use { it.write(json.toString().toByteArray()) }
        }.isSuccess
        Toast.makeText(this, if (ok) "Layout backed up" else "Backup failed", Toast.LENGTH_SHORT).show()
    }

    private fun readBackup(file: android.net.Uri) {
        val ok = runCatching {
            val json = org.json.JSONObject(contentResolver.openInputStream(file)!!.bufferedReader().use { it.readText() })
            require(json.has("tiles_json"))
            val edit = getSharedPreferences("pixit_se_prefs", MODE_PRIVATE).edit().clear()
            for (key in json.keys()) {
                val item = json.getJSONObject(key)
                when (item.getString("t")) {
                    "b" -> edit.putBoolean(key, item.getBoolean("v"))
                    "i" -> edit.putInt(key, item.getInt("v"))
                    "l" -> edit.putLong(key, item.getLong("v"))
                    "f" -> edit.putFloat(key, item.getDouble("v").toFloat())
                    "set" -> item.getJSONArray("v").let { a -> edit.putStringSet(key, (0 until a.length()).map { a.getString(it) }.toSet()) }
                    else -> edit.putString(key, item.getString("v"))
                }
            }
            check(edit.commit())
        }.isSuccess
        Toast.makeText(this, if (ok) "Layout restored" else "Not a Pixit backup", Toast.LENGTH_SHORT).show()
        if (ok) recreate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (::view.isInitialized) view.goHome()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::view.isInitialized && view.handleBack()) return
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        if (::view.isInitialized) {
            view.refreshAppsIfChanged()
            view.refreshWidget()
        }
    }

    override fun onDestroy() {
        if (packageReceiverRegistered) {
            runCatching { unregisterReceiver(packageChangeReceiver) }
            packageReceiverRegistered = false
        }
        if (::view.isInitialized) view.releaseResources()
        super.onDestroy()
    }

    private inner class PixitCanvasView(ctx: Context) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val sd = resources.displayMetrics.scaledDensity
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var searchFocused = false
        private var searchComposingLength = 0

        private var wallpaperReceiverRegistered = false

        private val wallpaperChangedReceiver =
            object : android.content.BroadcastReceiver() {
                override fun onReceive(
                    context: Context?,
                    intent: Intent?
                ) {
                    widget.onWallpaperChanged()
                }
            }

        private val clockTick = object : Runnable {
            override fun run() {
                invalidate()
                handler.postDelayed(this, 15_000L)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            handler.removeCallbacks(clockTick)
            clockTick.run()
            widget.start()

            if (wallpaperReceiverRegistered) return

            try {
                val filter = android.content.IntentFilter(
                    Intent.ACTION_WALLPAPER_CHANGED
                )

                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    context.registerReceiver(
                        wallpaperChangedReceiver,
                        filter,
                        Context.RECEIVER_NOT_EXPORTED
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.registerReceiver(wallpaperChangedReceiver, filter)
                }

                wallpaperReceiverRegistered = true
            } catch (e: Exception) {
                android.util.Log.w(
                    "PIXIT-SE",
                    "Wallpaper receiver registration failed",
                    e
                )
            }
        }

        override fun onDetachedFromWindow() {
            handler.removeCallbacks(clockTick)
            widget.stop()
            pets.stop()
            if (wallpaperReceiverRegistered) {
                try {
                    context.unregisterReceiver(wallpaperChangedReceiver)
                } catch (e: Exception) {
                    android.util.Log.w(
                        "PIXIT-SE",
                        "Wallpaper receiver unregistration failed",
                        e
                    )
                } finally {
                    wallpaperReceiverRegistered = false
                }
            }

            super.onDetachedFromWindow()
        }

        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isFilterBitmap = true
            alpha = 255
        }
        private val prefs = ctx.getSharedPreferences("pixit_se_prefs", Context.MODE_PRIVATE)
        private val handler = Handler(Looper.getMainLooper())
        private val scroller = OverScroller(ctx)
        private var velocity: VelocityTracker? = null
        private var cols = prefs.getInt("cols", 4).coerceIn(3, 5)
        private val rows = 4
        private val pages = 3
        private var showLabels = prefs.getBoolean("show_labels", true)
        private var currentPage = prefs.getInt("current_page", 0).coerceIn(0, pages - 1)
        private var apps: List<LauncherApp> = emptyList()
        private var appMap: Map<String, LauncherApp> = emptyMap()
        private var loadGeneration = 0
        private var needsSeed = false
        private var released = false
        private val tiles = mutableListOf<HomeTile>()
        private var drawerOpen = false
        private var customPromptOpen = false
        private var promptPressed = false
        private var customisationPage = false
        private var widgetEnginePage = false
        private val widget = PixitWidgetEngine(ctx, prefs) { invalidate() }
        private var customisationScroll = 0f
        private var customTouchStartY = 0f
        private var customTouchLastY = 0f
        private var customTouchMoved = false
        private var customBlurEnabled = prefs.getBoolean("custom_blur", true)

        private var iconScale = prefs.getFloat("icon_scale", 1.0f).coerceIn(0.8f, 1.4f)
        private var iconShape = prefs.getString("icon_shape", "Original") ?: "Original"
        private var iconSpacing = prefs.getInt("icon_spacing", 0).coerceIn(0, 8)
        private var labelScale = prefs.getFloat("label_scale", 1.0f).coerceIn(0.8f, 1.4f)
        private var customPromptBitmap: Bitmap? = null
        private var drawerScroll = 0
        private var drawerQuery = ""
        private var downX = 0f; private var downY = 0f; private var lastY = 0f; private var downScroll = 0
        private var moved = false
        private var drawerLongPressConsumed = false;
        private var homeLongPressConsumed = false; private var longPressTask: Runnable? = null
        private var dragTile: HomeTile? = null; private var drawerDragApp: Pair<String, String>? = null
        private var dragX = 0f; private var dragY = 0f; private var hoverCell: Pair<Int, Int>? = null
        private var folderPage = false
        private var backupPage = false
        private var dockPage = false
        private val dockStyle = DockStyle(this, prefs)
        private val photos = PhotoFrames(this)
        private val pets = DockPets(this, prefs)
        private var petPage = false
        private var petTouch = false
        private fun isPhoto(t: HomeTile) = t.pkg == PhotoFrames.PKG
        private var drawerOpacity = prefs.getInt("drawer_opacity", 30).coerceIn(0, 100)
        private val motion = DrawerMotion(this) { closeDrawer() }
        private var resizeId: String? = null
        private var editId: String? = null
        private var ignoreTouch = false
        private var resizeSnapshot: List<HomeTile> = emptyList()
        private var resizeMode = 0
        private val folders = FolderEngine(this, prefs, object : FolderHost {
            override fun drawFolderIcon(c: Canvas, pkg: String, rect: RectF) {
                val icon = appMap[pkg]?.icon ?: return
                val scale = iconScale
                val spacing = iconSpacing
                iconScale = 1f
                iconSpacing = 0
                drawStyledIcon(c, icon, rect)
                iconScale = scale
                iconSpacing = spacing
            }
            override fun appName(pkg: String) = appMap[pkg]?.label.orEmpty()
            override fun openApp(pkg: String) = launchPkg(pkg)
            override fun renameFolderById(id: String) = renameFolder(id)
            override fun editFolderApps(id: String) = chooseFolderApps(id)
            override fun resizeFolder(id: String, mode: Int) = setFolderMode(id, mode)
            override fun dragFromFolder(id: String, pkg: String, x: Float, y: Float) {
                folderDragSourceId = id
                drawerDragApp = pkg to appName(pkg)
                downX = x; downY = y; dragX = x; dragY = y
                moved = false
                hoverCell = null
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                invalidate()
            }
            override fun iconSize() = iconScale
            override fun folderShown(shown: Boolean) {
                if (!drawerOpen) (this@MainActivity).setCustomisationBlur(shown && customBlurEnabled)
            }
        })
        private var folderDragSourceId: String? = null

        init {
            needsSeed = !loadTiles()
            fitRows()
            refreshApps()
        }

        /** Moves anything saved below the last row (from the old 5-row grid) into free space. */
        private fun fitRows() {
            fun outside(t: HomeTile) = t.page >= 0 && t.row + folderSpan(t).second > rows
            var changed = false
            for (tile in tiles.filter { outside(it) }) {
                val taken = tiles.filter { it.page >= 0 && it.id != tile.id && !outside(it) }
                    .map { it.page to folderCells(it) }
                var moved: HomeTile? = null
                for (mode in listOf(tile.folderMode, 0)) {
                    val (w, h) = folderSpan(tile.copy(folderMode = mode))
                    for (step in 0 until pages) {
                        val page = (tile.page + step) % pages
                        for (r in 0..(rows - h)) for (col in 0..(cols - w)) {
                            if (moved != null) continue
                            val candidate = tile.copy(page = page, col = col, row = r, folderMode = mode)
                            val cells = folderCells(candidate)
                            if (taken.none { it.first == page && it.second.any { cell -> cell in cells } }) moved = candidate
                        }
                    }
                    if (moved != null) break
                }
                val found = moved ?: continue
                tiles[tiles.indexOfFirst { it.id == tile.id }] = found
                changed = true
            }
            if (changed) saveTiles()
        }

        private fun closeDrawer() {
            motion.reset()
            drawerOpen = false
            drawerQuery = ""
            drawerScroll = 0
            searchFocused = false
            searchComposingLength = 0
            scroller.forceFinished(true)
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(windowToken, 0)
            (this@MainActivity).setCustomisationBlur(false)
            invalidate()
        }

        fun goHome() {
            cancelDrag()
            customPromptOpen = false
            customPromptBitmap?.recycle()
            customPromptBitmap = null
            customisationPage = false
            widgetEnginePage = false
            folderPage = false
            backupPage = false
            dockPage = false
            petPage = false
            folders.close(false)
            editId = null
            currentPage = 0
            prefs.edit().putInt("current_page", 0).apply()
            if (drawerOpen) {
                hideKeyboard()
                motion.animateTo(0f)
            } else closeDrawer()
        }

        fun handleBack(): Boolean {
            if (customPromptOpen) {
                customPromptOpen = false
                customPromptBitmap?.recycle()
                customPromptBitmap = null
                invalidate()
                return true
            }
            if (petPage) {
                petPage = false
                invalidate()
                return true
            }
            if (dockPage) {
                dockPage = false
                invalidate()
                return true
            }
            if (backupPage) {
                backupPage = false
                invalidate()
                return true
            }
            if (folderPage) {
                folderPage = false
                invalidate()
                return true
            }
            if (widgetEnginePage) {
                widgetEnginePage = false
                invalidate()
                return true
            }
            if (customisationPage) {
                customisationPage = false
                (this@MainActivity).setCustomisationBlur(false)
                invalidate()
                return true
            }
            if (folders.isOpen) { folders.close(); return true }
            if (editId != null) { editId = null; invalidate(); return true }
            if (drawerDragApp != null || dragTile != null) { cancelDrag(); invalidate(); return true }
            if (drawerOpen) { hideKeyboard(); motion.animateTo(0f); return true }
            if (currentPage != 0) {
                currentPage = 0
                prefs.edit().putInt("current_page", currentPage).apply()
                invalidate()
                return true
            }
            return true
        }

        private fun loadApps(): List<LauncherApp> {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val seen = HashSet<String>()
            val pack = prefs.getString("icon_pack", null)?.let { IconPack.load(pm, it) }
            return pm.queryIntentActivities(intent, 0).mapNotNull { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == packageName) return@mapNotNull null
                val label = ri.loadLabel(pm).toString()
                val bmp = runCatching {
                    val dr = pack?.icon(pkg, ri.activityInfo.name) ?: ri.loadIcon(pm)
                    Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888).also { b ->
                        val c = Canvas(b); dr.setBounds(0, 0, 192, 192); dr.draw(c)
                    }
                }.getOrElse { Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888) }
                LauncherApp(if (seen.add(pkg)) pkg else "$pkg/${ri.activityInfo.name}", label, bmp)
            }.distinctBy { it.pkg }.sortedBy { it.label.lowercase(Locale.getDefault()) }
        }

        /** Reloading every icon on each resume made the home screen blink. */
        fun refreshAppsIfChanged() {
            if (apps.isEmpty()) return
            val known = apps.map { it.pkg.substringBefore('/') }.toSet()
            Thread {
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val now = packageManager.queryIntentActivities(intent, 0)
                    .mapNotNull { it.activityInfo?.packageName }
                    .filter { it != packageName }
                    .toSet()
                if (now != known) post { refreshApps() }
            }.start()
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (hasWindowFocus) widget.refreshStatus()
        }

        fun refreshApps() {
            val generation = ++loadGeneration
            Thread {
                val loaded = loadApps()
                handler.post { if (!released && generation == loadGeneration) applyApps(loaded) }
            }.start()
        }

        private fun applyApps(refreshed: List<LauncherApp>) {
            val refreshedPackages = refreshed.mapTo(mutableSetOf()) { it.pkg }
            tiles.flatMap { t -> t.folder.map { it.first } + t.pkg }.forEach { pkg ->
                if (runCatching { packageManager.getApplicationInfo(pkg.substringBefore('/'), 0) }.isSuccess) {
                    refreshedPackages.add(pkg)
                }
            }
            removeUnavailableApps(refreshedPackages)

            val oldIcons = apps.map { it.icon }
            apps = refreshed
            appMap = refreshed.associateBy { it.pkg }
            oldIcons.forEach { old ->
                if (refreshed.none { it.icon === old } && !old.isRecycled) old.recycle()
            }
            if (needsSeed && tiles.isEmpty() && apps.isNotEmpty()) {
                needsSeed = false
                seedDefaultTiles()
            }
            invalidate()
        }

        fun removePackageFromHome(pkg: String) {
            val changed = removeUnavailableApps(
                tiles.flatMap { t -> t.folder.map { it.first } + t.pkg }
                    .filter { it.substringBefore('/') != pkg }.toSet()
            )
            if (changed) invalidate()
        }

        private fun removeUnavailableApps(availablePackages: Set<String>): Boolean {
            var changed = false
            val iterator = tiles.listIterator()
            while (iterator.hasNext()) {
                val tile = iterator.next()
                if (isPhoto(tile)) continue
                if (tile.folder.isEmpty()) {
                    if (tile.pkg !in availablePackages) {
                        iterator.remove()
                        changed = true
                    }
                    continue
                }

                val oldSize = tile.folder.size
                tile.folder.removeAll { it.first !in availablePackages }
                if (tile.folder.size != oldSize) changed = true
                when (tile.folder.size) {
                    0 -> {
                        iterator.remove()
                        changed = true
                    }
                    1 -> {
                        val only = tile.folder.first()
                        iterator.set(
                            HomeTile(tile.id, tile.page, tile.col, tile.row,
                                only.first, only.second)
                        )
                        changed = true
                    }
                    else -> {
                        if (tile.pkg !in availablePackages) {
                            val first = tile.folder.first()
                            iterator.set(tile.copy(pkg = first.first))
                            changed = true
                        }
                    }
                }
            }
            if (changed) saveTiles()
            return changed
        }

        fun releaseResources() {
            longPressTask?.let { handler.removeCallbacks(it) }
            longPressTask = null
            velocity?.recycle()
            velocity = null
            customPromptBitmap?.takeUnless { it.isRecycled }?.recycle()
            customPromptBitmap = null
            released = true
            apps.forEach { if (!it.icon.isRecycled) it.icon.recycle() }
        }

        private fun filteredApps(): List<LauncherApp> {
            val shown = apps.filter { it.pkg !in hiddenApps() }
            val matching = if (drawerQuery.isBlank()) shown else shown.filter {
                it.label.contains(drawerQuery, true) || it.pkg.contains(drawerQuery, true)
            }
            if (drawerQuery.isNotBlank()) return matching

            val recentPkgs = prefs.getString("recent_apps", "").orEmpty()
                .split("|").filter { it.isNotBlank() && it !in hiddenApps() }.take(4)
            val recent = recentPkgs.mapNotNull { appMap[it] }
            return recent + matching.filterNot { it.pkg in recentPkgs }
        }
        private fun drawerList(): List<LauncherApp> {
            if (drawerQuery.isNotBlank()) return filteredApps()
            val recent = prefs.getString("recent_apps", "").orEmpty()
                .split("|").filter { it.isNotBlank() && it !in hiddenApps() }.take(4)
            return filteredApps().filterNot { it.pkg in recent }
        }

        private fun submitSearch() {
            val first = if (drawerQuery.isBlank()) null else drawerList().firstOrNull()
            searchFocused = false
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(windowToken, 0)
            first?.let { launchPkg(it.pkg) }
            invalidate()
        }

        private fun launchPkg(pkg: String) {
            val launch = if ('/' in pkg) Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(pkg.substringBefore('/'), pkg.substringAfter('/'))
            else packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                val previous = prefs.getString("recent_apps", "").orEmpty()
                    .split("|").filter { it.isNotBlank() && it != pkg }
                prefs.edit().putString(
                    "recent_apps",
                    (listOf(pkg) + previous).take(4).joinToString("|")
                ).apply()
                runCatching { startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { Toast.makeText(context, "Cannot open app", Toast.LENGTH_SHORT).show() }
            } else {
                Toast.makeText(context, "Cannot open app", Toast.LENGTH_SHORT).show()
            }
        }

        



        private fun seedDefaultTiles() {
            tiles.clear()
            val wanted = listOf(
                Intent(Intent.ACTION_DIAL),
                Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("smsto:")),
                Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com")),
                Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            ).mapNotNull { intent ->
                val preferred = packageManager.resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                preferred?.activityInfo?.packageName?.let { appMap[it] }
                    ?: packageManager.queryIntentActivities(intent, 0)
                        .firstNotNullOfOrNull { appMap[it.activityInfo.packageName] }
            }
            val dockApps = (wanted + apps).distinctBy { it.pkg }.take(cols)
            dockApps.forEachIndexed { idx, app -> tiles += HomeTile("dock_$idx", -1, idx, 0, app.pkg, app.label) }
            apps.filterNot { it in dockApps }.take(cols * 2).forEachIndexed { idx, app -> tiles += HomeTile("home_$idx", 0, idx % cols, idx / cols, app.pkg, app.label) }
            saveTiles()
        }

        private fun saveTiles() {
            val arr = JSONArray()
            for (t in tiles) {
                val fArr = JSONArray()
                for ((pPkg, pLbl) in t.folder) fArr.put(JSONObject().put("pkg", pPkg).put("label", pLbl))
                arr.put(JSONObject().put("id", t.id).put("page", t.page).put("col", t.col).put("row", t.row).put("pkg", t.pkg).put("label", t.label).put("folder", fArr).put("folderMode", t.folderMode))
            }
            prefs.edit().putString("tiles_json", arr.toString()).apply()
        }

        private fun loadTiles(): Boolean {
            val raw = prefs.getString("tiles_json", null) ?: return false
            return runCatching {
                val arr = JSONArray(raw); tiles.clear()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val fList = mutableListOf<Pair<String, String>>()
                    val fArr = o.optJSONArray("folder") ?: JSONArray()
                    for (j in 0 until fArr.length()) { val fo = fArr.getJSONObject(j); fList += fo.getString("pkg") to fo.getString("label") }
                    tiles += HomeTile(o.getString("id"), o.optInt("page", 0), o.optInt("col", 0), o.optInt("row", 0), o.getString("pkg"), o.getString("label"), fList, o.optInt("folderMode", 0).coerceIn(0, 3))
                }
                true
            }.getOrElse {
                tiles.clear()
                prefs.edit().putString("tiles_json_broken", raw).apply()
                false
            }
        }

        private fun sidePad() = 16f * d
        private fun gridRect() = RectF(
            sidePad(),
            if (widget.enabled && currentPage == 0) homeWidgetRect().bottom + 12f * d
            else paddingTop + 116f * d,
            width - sidePad(),
            (height - paddingBottom - 206f * d).coerceAtLeast(paddingTop + 360f * d)
        )

        private fun homeWidgetRect(): RectF {
            val insets = rootWindowInsets
            val statusTop = if (android.os.Build.VERSION.SDK_INT >= 30) {
                insets?.getInsets(
                    android.view.WindowInsets.Type.statusBars() or
                    android.view.WindowInsets.Type.displayCutout()
                )?.top ?: 0
            } else {
                @Suppress("DEPRECATION")
                insets?.stableInsetTop ?: 0
            }
            val top = max(paddingTop, statusTop).toFloat() + 12f * d
            return widget.homeRect(width, sidePad(), top)
        }

        private fun bottomInset(): Float {
            @Suppress("DEPRECATION")
            val stable = rootWindowInsets?.stableInsetBottom ?: 0
            return max(paddingBottom, stable).toFloat()
        }

        fun refreshWidget() = widget.start()

        private fun dockRect() = RectF(sidePad(), height - paddingBottom - 190f * d, width - sidePad(), height - paddingBottom - 104f * d)
        private fun pillRect() = RectF(sidePad(), height - paddingBottom - 88f * d, width - sidePad(), height - paddingBottom - 30f * d)

        private fun folderSpan(t: HomeTile): Pair<Int, Int> {
            if ((t.folder.size <= 1 && !isPhoto(t)) || t.page < 0) return 1 to 1
            return when (t.folderMode) {
                2 -> 2 to 2
                1 -> 2 to 1
                3 -> 1 to 2
                else -> 1 to 1
            }
        }

        private fun tileBounds(g: RectF, t: HomeTile): RectF {
            val (spanC, spanR) = folderSpan(t)
            val cw = g.width() / cols; val ch = g.height() / rows
            val safeCol = t.col.coerceIn(0, (cols - spanC).coerceAtLeast(0))
            val safeRow = t.row.coerceIn(0, (rows - spanR).coerceAtLeast(0))
            return RectF(
                g.left + safeCol * cw + 5f * d,
                g.top + safeRow * ch + 5f * d,
                g.left + (safeCol + spanC) * cw - 5f * d,
                g.top + (safeRow + spanR) * ch - 5f * d
            )
        }

        private fun folderCells(t: HomeTile): Set<Pair<Int, Int>> {
            val (sc, sr) = folderSpan(t)
            val safeCol = t.col.coerceIn(0, (cols - sc).coerceAtLeast(0))
            val safeRow = t.row.coerceIn(0, (rows - sr).coerceAtLeast(0))
            val set = mutableSetOf<Pair<Int, Int>>()
            for (r in safeRow until (safeRow + sr).coerceAtMost(rows)) {
                for (c in safeCol until (safeCol + sc).coerceAtMost(cols)) set += c to r
            }
            return set
        }

        private fun reflowForFolder(folder: HomeTile) {
            if (!placeFolder(folder)) {
                folder.folderMode = 0
                placeFolder(folder)
            }
        }

        /** Moves tiles out of the folder's way. Changes nothing if they cannot all fit. */
        private fun placeFolder(folder: HomeTile): Boolean {
            if (folder.page < 0 || (folder.folder.size <= 1 && !isPhoto(folder))) return true
            val (w, h) = folderSpan(folder)
            val anchor = folder.copy(
                col = folder.col.coerceIn(0, (cols - w).coerceAtLeast(0)),
                row = folder.row.coerceIn(0, (rows - h).coerceAtLeast(0))
            )
            val taken = List(pages) { mutableSetOf<Pair<Int, Int>>() }
            val anchorPage = anchor.page.coerceIn(0, pages - 1)
            taken[anchorPage].addAll(folderCells(anchor))
            val result = mutableListOf(anchor)
            val moving = mutableListOf<HomeTile>()
            tiles.filter { it.page >= 0 && it.id != anchor.id }.forEach { t ->
                val (tw, th) = folderSpan(t)
                val cells = folderCells(t)
                val page = t.page.coerceIn(0, pages - 1)
                if (cells.size == tw * th && cells.none { it in taken[page] }) taken[page].addAll(cells)
                else moving.add(t)
            }
            for (t in moving) {
                val (tw, th) = folderSpan(t)
                var spot: HomeTile? = null
                for (offset in 0 until pages) {
                    val page = (t.page.coerceAtLeast(0) + offset) % pages
                    for (r in 0..(rows - th)) for (col in 0..(cols - tw)) {
                        if (spot != null) continue
                        val candidate = t.copy(page = page, col = col, row = r)
                        if (folderCells(candidate).none { it in taken[page] }) spot = candidate
                    }
                    if (spot != null) break
                }
                val found = spot ?: return false
                taken[found.page].addAll(folderCells(found))
                result.add(found)
            }
            result.forEach { n ->
                val index = tiles.indexOfFirst { it.id == n.id }
                if (index >= 0) tiles[index] = n
            }
            return true
        }

        private fun setFolderMode(id: String, mode: Int) {
            val folder = tiles.firstOrNull { it.id == id } ?: return
            val old = folder.folderMode
            folder.folderMode = mode
            if (!placeFolder(folder)) {
                folder.folderMode = old
                Toast.makeText(context, "Not enough free space for that size", Toast.LENGTH_SHORT).show()
            }
            saveTiles()
            invalidate()
        }

        /** Sizes are worked out from where the drag started, so other icons return when you drag back. */
        private fun dragResize(dx: Float, dy: Float, g: RectF) {
            val id = resizeId ?: return
            val start = resizeSnapshot.firstOrNull { it.id == id } ?: return
            val (startW, startH) = folderSpan(start)
            val wide = (startW + Math.round(dx / (g.width() / cols))).coerceIn(1, 2)
            val tall = (startH + Math.round(dy / (g.height() / rows))).coerceIn(1, 2)
            val mode = if (wide == 2 && tall == 2) 2 else if (wide == 2) 1 else if (tall == 2) 3 else 0
            if (mode == resizeMode) return
            resizeMode = mode
            tiles.clear()
            tiles.addAll(resizeSnapshot.map { it.copy() })
            setFolderMode(id, mode)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }

        private fun chooseFolderApps(id: String) {
            val folder = tiles.firstOrNull { it.id == id } ?: return
            val list = apps.toList()
            val checked = BooleanArray(list.size) { i -> folder.folder.any { it.first == list[i].pkg } }
            AlertDialog.Builder(context)
                .setTitle("Apps in folder")
                .setMultiChoiceItems(list.map { it.label }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Done") { _, _ ->
                    val target = tiles.firstOrNull { it.id == id } ?: return@setPositiveButton
                    val wanted = list.filterIndexed { i, _ -> checked[i] }
                    target.folder.removeAll { item -> wanted.none { it.pkg == item.first } }
                    wanted.forEach { app ->
                        if (target.folder.none { it.first == app.pkg }) target.folder.add(app.pkg to app.label)
                    }
                    if (target.folder.size <= 1) {
                        folders.close(false)
                        val only = target.folder.firstOrNull()
                        tiles.removeAll { it.id == id }
                        if (only != null) tiles.add(HomeTile(id, target.page, target.col, target.row, only.first, only.second))
                    }
                    saveTiles()
                    invalidate()
                }
                .show()
        }

        private fun pickPhoto(id: String) {
            prefs.edit().putString("photo_pending", id).apply()
            (this@MainActivity).openPhotoPicker()
        }

        private fun photoMenu(id: String) {
            AlertDialog.Builder(context)
                .setTitle("Photo frame")
                .setItems(arrayOf("Change photo", "Remove frame")) { _, choice ->
                    if (choice == 0) pickPhoto(id) else {
                        tiles.firstOrNull { it.id == id }?.let { photos.delete(it.label) }
                        tiles.removeAll { it.id == id }
                        saveTiles()
                        invalidate()
                    }
                }
                .show()
        }

        fun photoPicked(uri: android.net.Uri) {
            val id = prefs.getString("photo_pending", null) ?: return
            photos.copyIn(uri) { file ->
                val tile = tiles.firstOrNull { it.id == id }
                if (tile == null) photos.delete(file) else {
                    photos.delete(tile.label)
                    tile.label = file
                    saveTiles()
                    invalidate()
                }
            }
        }

        private fun addPhotoFrame() {
            val frame = HomeTile("photo_${System.nanoTime()}", 0, 0, 0, PhotoFrames.PKG, "", folderMode = 2)
            val taken = tiles.filter { it.page >= 0 }.map { it.page to folderCells(it) }
            for (offset in 0 until pages) {
                val page = (currentPage + offset) % pages
                for (r in 0..(rows - 2)) for (col in 0..(cols - 2)) {
                    val candidate = frame.copy(page = page, col = col, row = r)
                    val cells = folderCells(candidate)
                    if (taken.any { it.first == page && it.second.any { cell -> cell in cells } }) continue
                    tiles.add(candidate)
                    saveTiles()
                    goHome()
                    currentPage = page
                    prefs.edit().putInt("current_page", page).apply()
                    invalidate()
                    return
                }
            }
            Toast.makeText(context, "No free 2×2 space. Move some icons first.", Toast.LENGTH_LONG).show()
        }

        private fun hiddenApps(): Set<String> = prefs.getStringSet("hidden_apps", emptySet()).orEmpty()

        private fun chooseHiddenApps() {
            val list = apps.toList()
            val hidden = hiddenApps()
            val checked = BooleanArray(list.size) { list[it].pkg in hidden }
            AlertDialog.Builder(context)
                .setTitle("Hide from app drawer")
                .setMultiChoiceItems(list.map { it.label }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save") { _, _ ->
                    val next = list.filterIndexed { i, _ -> checked[i] }.map { it.pkg }.toSet()
                    prefs.edit().putStringSet("hidden_apps", next).apply()
                    invalidate()
                }
                .show()
        }

        private fun hideKeyboard() {
            searchFocused = false
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(windowToken, 0)
        }

        private fun dockSlot(dock: RectF, col: Int) = RectF(
            dock.left + col * (dock.width() / cols) + 6f * d, dock.top + 8f * d,
            dock.left + (col + 1) * (dock.width() / cols) - 6f * d, dock.bottom - 8f * d
        )

        private fun tapTile(t: HomeTile, cell: RectF, label: Boolean, x: Float, y: Float) {
            if (isPhoto(t)) {
                if (t.label.isEmpty()) pickPhoto(t.id) else photoMenu(t.id)
                return
            }
            if (t.folder.size <= 1) {
                launchPkg(t.pkg)
                return
            }
            val mode = if (t.page < 0) 0 else t.folderMode
            val quick = folders.quickTarget(t, cell, mode, label, x, y)
            if (quick != null) launchPkg(quick) else folders.open(t.id, folders.card(cell, mode, label))
        }

        private fun hitTile(x: Float, y: Float) = tiles.lastOrNull { it.page == currentPage && tileBounds(gridRect(), it).contains(x, y) }
        private fun hitCell(x: Float, y: Float, g: RectF) = if (!g.contains(x, y)) null else (((x - g.left) / (g.width() / cols)).toInt().coerceIn(0, cols - 1) to ((y - g.top) / (g.height() / rows)).toInt().coerceIn(0, rows - 1))
        private fun drawerTop() = paddingTop + 84f * d
private fun drawerGridTop() = drawerTop() + if (drawerQuery.isBlank()) 142f * d else 0f; private fun drawerCellH() = 98f * d; private fun drawerCellW() = (width - sidePad() * 2f) / cols
        private fun maxDrawerScroll(count: Int) = max(0, (((count + cols - 1) / cols) * drawerCellH() + 48f * d - (height - paddingBottom - drawerGridTop()).coerceAtLeast(1f)).toInt())
        override fun computeScroll() { if (scroller.computeScrollOffset()) { drawerScroll = scroller.currY; postInvalidateOnAnimation() } }

        private fun drawLiquidGlass(c: Canvas, rect: RectF, radius: Float, alphaScale: Float = 1f) {
            val prevStyle = p.style; val prevShader = p.shader; val prevStroke = p.strokeWidth
            p.style = Paint.Style.FILL
            p.shader = LinearGradient(rect.left, rect.top, rect.left, rect.bottom, intArrayOf(
                Color.argb((110 * alphaScale).toInt().coerceIn(0, 255), 255, 255, 255),
                Color.argb((52 * alphaScale).toInt().coerceIn(0, 255), 220, 235, 255),
                Color.argb((74 * alphaScale).toInt().coerceIn(0, 255), 20, 26, 40)
            ), floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, radius, radius, p)
            p.shader = null
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.3f * d; p.color = Color.argb((150 * alphaScale).toInt().coerceIn(0, 255), 255, 255, 255)
            c.drawRoundRect(rect, radius, radius, p)
            p.style = prevStyle; p.shader = prevShader; p.strokeWidth = prevStroke
        }

        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            if (customisationPage) {
                drawCustomisationPage(c)
                return
            }
            val g = gridRect(); val dock = dockRect(); val pill = pillRect()
            val draggingAny = dragTile != null || drawerDragApp != null
            val shownDrawer = if (drawerOpen && !draggingAny) motion.progress else 0f
            val homeAlpha = (1f - shownDrawer) * (1f - folders.openAmount)
            if (shownDrawer < 1f) {
                val homeLayer = if (homeAlpha < 1f) c.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (homeAlpha * 255).toInt()) else c.save()
                if (widget.enabled && currentPage == 0) widget.drawHome(c, homeWidgetRect())
tiles.filter { it.page == currentPage }.forEach { t -> drawTile(c, t, tileBounds(g, t), if (dragTile?.id == t.id) 75 else 255) }
                dockStyle.draw(c, dock, width.toFloat())
                tiles.filter { it.page == -1 }.sortedBy { it.col }.take(cols).forEach { t ->
                    drawTile(c, t, dockSlot(dock, t.col), if (dragTile?.id == t.id) 75 else 255, false)
                }
                drawLiquidGlass(c, pill, 29f * d, 1.0f)
                p.color = Color.WHITE; p.textSize = 15f * sd; p.textAlign = Paint.Align.LEFT; c.drawText("G  Search Google", pill.left + 22f * d, pill.centerY() + 5.5f * sd, p)
                pets.draw(c, dock, width.toFloat(), paddingTop + 24f * d)
                val editing = tiles.firstOrNull { it.id == editId && it.page == currentPage }
                if (editing != null && !draggingAny) {
                    folders.drawEdit(c, folders.card(tileBounds(g, editing), editing.folderMode, showLabels),
                        editing.folderMode, width.toFloat(), g.top)
                }
                if (draggingAny && moved) drawDropBar(c)
                if (draggingAny) {
                    val sourceTile = dragTile
                    val ghost = if (sourceTile != null) {
                        sourceTile.copy(id = "drag_ghost", page = currentPage, col = 0, row = 0)
                    } else {
                        HomeTile("drag_ghost", currentPage, 0, 0, drawerDragApp?.first ?: "", drawerDragApp?.second ?: "")
                    }
                    val sourceBounds = sourceTile?.let { tileBounds(g, it) }
                    val ghostWidth = sourceBounds?.width() ?: 84f * d
                    val ghostHeight = sourceBounds?.height() ?: 92f * d
                    drawTile(
                        c, ghost,
                        RectF(dragX - ghostWidth / 2f, dragY - ghostHeight / 2f,
                            dragX + ghostWidth / 2f, dragY + ghostHeight / 2f),
                        240
                    )
                }
                c.restoreToCount(homeLayer)
            }
            if (drawerOpen && !draggingAny) {
                
                p.shader = null
                p.style = Paint.Style.FILL
                p.color = Color.argb((drawerOpacity * 255 / 100 * shownDrawer).toInt(), 13, 17, 32)
                c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
                val sheet = c.save()
                c.translate(0f, (1f - shownDrawer) * motion.range())
                c.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (shownDrawer * 1.5f * 255).toInt().coerceIn(0, 255))


                // Glass search field
                val bar = RectF(
                    sidePad(), paddingTop + 32f * d,
                    width - sidePad(), paddingTop + 82f * d
                )
                p.color = Color.argb(48, 255, 255, 255)
                c.drawRoundRect(bar, 24f * d, 24f * d, p)

                p.style = Paint.Style.STROKE
                p.strokeWidth = 1f * d
                p.color = Color.argb(75, 255, 255, 255)
                c.drawRoundRect(bar, 24f * d, 24f * d, p)
                p.style = Paint.Style.FILL

                p.color = Color.WHITE
                p.alpha = 255
                p.textSize = 14f * sd
                p.textAlign = Paint.Align.LEFT
                c.drawText(
                    if (drawerQuery.isBlank()) "⌕   Search apps..." else "⌕   $drawerQuery",
                    bar.left + 18f * d,
                    bar.centerY() + 5f * sd,
                    p
                )

                val recentPkgs = prefs.getString("recent_apps", "").orEmpty()
                    .split("|").filter { it.isNotBlank() && it !in hiddenApps() }.take(4)
                val recentApps = recentPkgs.mapNotNull { appMap[it] }
                val list = drawerList()
                val cw = drawerCellW()
                val ch = drawerCellH()
                val sectionTop = drawerTop()
                val recentTitleY = sectionTop + 20f * d
                val recentIconY = sectionTop + 38f * d

                c.save()
                c.clipRect(sidePad(), sectionTop, width - sidePad(), (height - paddingBottom).toFloat())

                if (drawerQuery.isBlank()) {
                    p.color = Color.WHITE
                    p.textSize = 14f * sd
                    p.textAlign = Paint.Align.LEFT
                    c.drawText("Recently opened", sidePad(), recentTitleY, p)

                    recentApps.forEachIndexed { index, app ->
                        val x = sidePad() + index * (width - sidePad() * 2f) / 4f
                        val center = x + (width - sidePad() * 2f) / 8f
                        drawStyledIcon(c, app.icon,
                            RectF(center - 23f * d, recentIconY,
                                  center + 23f * d, recentIconY + 46f * d))
                        if (showLabels) {
                            p.color = Color.WHITE
                            p.textSize = 10f * sd
                            p.textAlign = Paint.Align.CENTER
                            c.drawText(app.label.take(12), center,
                                recentIconY + 62f * d, p)
                        }
                    }
                    p.color = Color.WHITE
                    p.textSize = 14f * sd
                    p.textAlign = Paint.Align.LEFT
                    c.drawText("All Apps", sidePad(),
                        sectionTop + 126f * d, p)
                }

                val top0 = sectionTop + if (drawerQuery.isBlank()) 142f * d else 0f
                c.save()
                c.clipRect(sidePad(), top0, width - sidePad(), (height - paddingBottom).toFloat())
                list.forEachIndexed { idx, app ->
                    val y = top0 + (idx / cols) * ch - drawerScroll
                    if (y + ch < top0 || y > height) return@forEachIndexed
                    val x = sidePad() + (idx % cols) * cw

                    iconPaint.alpha = 255
                    iconPaint.colorFilter = null
                    drawStyledIcon(
                        c, app.icon,
                        RectF(
                            x + cw / 2f - 24f * d,
                            y + 8f * d,
                            x + cw / 2f + 24f * d,
                            y + 56f * d
                        )
                    )

                    
                    if (showLabels) {
                        p.alpha = 255
                        p.color = Color.WHITE
                        p.textSize = 11f * sd
                        p.textAlign = Paint.Align.CENTER
                        c.drawText(
                            app.label.take(13),
                            x + cw / 2f,
                            y + 76f * d,
                            p
                        )
                    }
                }
                c.restore()
                c.restore()
                c.restoreToCount(sheet)
            }
            folders.drawOpen(c, tiles.firstOrNull { it.id == folders.openId }, width, height)
                    if (customPromptOpen) drawCustomisationPrompt(c)
        }

        private fun drawStyledIcon(
        c: Canvas,
        bmp: Bitmap,
        rect: RectF
    ) {
        val save = c.save()

        iconPaint.alpha = 255
        iconPaint.colorFilter = null
        iconPaint.isFilterBitmap = true

        val scaledW = rect.width() * iconScale
        val scaledH = rect.height() * iconScale
        val inset = iconSpacing * d * iconScale
        val iconRect = RectF(
            rect.centerX() - scaledW / 2f + inset,
            rect.centerY() - scaledH / 2f + inset,
            rect.centerX() + scaledW / 2f - inset,
            rect.centerY() + scaledH / 2f - inset
        )

        if (iconShape != "Original") {
            val path = android.graphics.Path()

            when (iconShape) {
                "Circle" -> path.addCircle(
                    iconRect.centerX(),
                    iconRect.centerY(),
                    minOf(iconRect.width(), iconRect.height()) / 2f,
                    android.graphics.Path.Direction.CW
                )
                "Rounded" -> path.addRoundRect(
                    iconRect, 10f * d, 10f * d,
                    android.graphics.Path.Direction.CW
                )
                "Squircle" -> path.addRoundRect(
                    iconRect, 16f * d, 16f * d,
                    android.graphics.Path.Direction.CW
                )
            }

            c.clipPath(path)
        }

        c.drawBitmap(bmp, null, iconRect, iconPaint)
        c.restoreToCount(save)
    }

    private fun drawTile(c: Canvas, t: HomeTile, r: RectF, alpha: Int, showLabelOverride: Boolean = showLabels) {
            p.alpha = 255; p.colorFilter = null; p.isFilterBitmap = true
            val prevFilter = p.isFilterBitmap
            p.isFilterBitmap = true
            if (isPhoto(t)) {
                photos.draw(c, t.label, folders.card(r, t.folderMode, showLabelOverride), folders.cornerRadius(), alpha)
            } else if (t.folder.size > 1) {
                folders.drawClosed(c, t, r, if (t.page < 0) 0 else t.folderMode, alpha, showLabelOverride)
            } else {
                val iconSide = (48f - iconSpacing * 2f) * d * iconScale
                val iconCenterY = r.top + 30f * d
                val iconRect = RectF(
                    r.centerX() - iconSide / 2f, iconCenterY - iconSide / 2f,
                    r.centerX() + iconSide / 2f, iconCenterY + iconSide / 2f
                )
                appMap[t.pkg]?.icon?.let { bmp ->
                    val save = c.save()
                    if (iconShape != "Original") {
                        val path = android.graphics.Path()
                        when (iconShape) {
                            "Circle" -> path.addCircle(
                                iconRect.centerX(), iconRect.centerY(),
                                iconSide / 2f, android.graphics.Path.Direction.CW
                            )
                            "Rounded" -> path.addRoundRect(
                                iconRect, 10f * d, 10f * d,
                                android.graphics.Path.Direction.CW
                            )
                            "Squircle" -> path.addRoundRect(
                                iconRect, 16f * d, 16f * d,
                                android.graphics.Path.Direction.CW
                            )
                        }
                        c.clipPath(path)
                    }
                    c.drawBitmap(bmp, null, iconRect, iconPaint)
                    c.restoreToCount(save)
                }
                if (showLabelOverride) {
                    p.color = Color.WHITE
                    p.textSize = 11f * sd * labelScale
                    p.textAlign = Paint.Align.CENTER
                    c.drawText(t.label.take(12), r.centerX(), iconRect.bottom + 15f * sd, p)
                }
            }
            p.isFilterBitmap = prevFilter
            p.alpha = 255
        }

        private var edgeDirection = 0
        private val edgeFlip = object : Runnable {
            override fun run() {
                if (edgeDirection == 0 || (dragTile == null && drawerDragApp == null)) return
                currentPage = (currentPage + edgeDirection).coerceIn(0, pages - 1)
                prefs.edit().putInt("current_page", currentPage).apply()
                invalidate()
                handler.postDelayed(this, 700L)
            }
        }

        private var dropBarStart = 0L
        private val dropLabels = listOf("App info", "Remove", "Uninstall")

        private val dropBarTopOffset = 76f

        private fun dropRect(i: Int): RectF {
            val gap = 9f * d
            val w = (width - sidePad() * 2f - gap * 2f) / 3f
            val left = sidePad() + i * (w + gap)
            val top = paddingTop + dropBarTopOffset * d
            return RectF(left, top, left + w, top + 58f * d)
        }

        private fun dropActionAt(x: Float, y: Float): Int {
            if (y < paddingTop + (dropBarTopOffset - 8f) * d ||
                y > paddingTop + (dropBarTopOffset + 66f) * d) return -1
            return (0..2).firstOrNull { dropRect(it).contains(x, y) } ?: -1
        }

        private fun dropPackage(): String? =
            drawerDragApp?.first ?: dragTile?.takeIf { it.folder.size <= 1 && !isPhoto(it) }?.pkg

        private fun dropEnabled(i: Int) =
            if (i == 1) dragTile != null || folderDragSourceId != null else dropPackage() != null

        private fun drawDropBar(c: Canvas) {
            if (dropBarStart == 0L) dropBarStart = android.os.SystemClock.uptimeMillis()
            val t = ((android.os.SystemClock.uptimeMillis() - dropBarStart) / 220f).coerceIn(0f, 1f)
            val hover = dropActionAt(dragX, dragY)
            c.save()
            // Slide the controls down from just above their final position.
            // Do not translate by paddingTop: that previously pushed them behind the status bar.
            c.translate(0f, -(1f - t) * 62f * d)

            p.shader = null
            p.style = Paint.Style.FILL
            p.textAlign = Paint.Align.CENTER
            p.typeface = android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL
            )
            p.textSize = 13f * sd

            dropLabels.forEachIndexed { i, label ->
                val r = dropRect(i)
                val enabled = dropEnabled(i)
                val selected = enabled && hover == i
                val accent = when (i) {
                    0 -> Color.rgb(0, 122, 255)
                    2 -> Color.rgb(220, 55, 55)
                    else -> Color.rgb(90, 100, 115)
                }

                // Translucent light glass surface with a subtle outline.
                p.color = when {
                    selected -> Color.argb(238, 247, 249, 255)
                    enabled -> Color.argb(218, 246, 248, 252)
                    else -> Color.argb(145, 220, 224, 232)
                }
                p.style = Paint.Style.FILL
                c.drawRoundRect(r, 17f * d, 17f * d, p)

                p.color = when {
                    selected -> accent
                    enabled -> Color.argb(100, 90, 100, 115)
                    else -> Color.argb(55, 90, 100, 115)
                }
                p.style = Paint.Style.STROKE
                p.strokeWidth = (if (selected) 1.8f else 1f) * d
                c.drawRoundRect(r, 17f * d, 17f * d, p)

                p.style = Paint.Style.FILL
                p.color = when {
                    !enabled -> Color.argb(95, 70, 75, 85)
                    selected -> accent
                    else -> Color.rgb(35, 42, 54)
                }
                c.drawText(label, r.centerX(), r.centerY() + 4.5f * sd, p)
            }
            p.style = Paint.Style.FILL
            p.alpha = 255
            c.restore()
            if (t < 1f) postInvalidateOnAnimation()
        }

        private fun applyDropAction(action: Int) {
            val pkg = dropPackage()
            val tile = dragTile
            val source = folderDragSourceId
            val app = drawerDragApp
            val enabled = dropEnabled(action)
            cancelDrag()
            if (!enabled) return
            if (action == 1) {
                if (source != null && app != null) removeFolderApp(source, app.first)
                else if (tile != null) {
                    tiles.removeAll { it.id == tile.id }
                    if (isPhoto(tile)) photos.delete(tile.label)
                    saveTiles()
                }
                return
            }
            if (pkg == null) return
            val uninstall = action == 2
            val system = runCatching {
                packageManager.getApplicationInfo(pkg.substringBefore('/'), 0).flags and
                    android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0
            }.getOrDefault(false)
            if (uninstall && system) {
                Toast.makeText(context, "System apps can't be uninstalled", Toast.LENGTH_SHORT).show()
                return
            }
            runCatching {
                startActivity(Intent(
                    if (uninstall) Intent.ACTION_DELETE else Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:${pkg.substringBefore('/')}")
                ))
            }.onFailure {
                Toast.makeText(context, "Unable to open that screen", Toast.LENGTH_SHORT).show()
            }
        }

        private fun updateEdge(x: Float, y: Float) {
            val next = when {
                dockRect().contains(x, y) || dropActionAt(x, y) >= 0 -> 0
                x < 28f * d -> -1
                x > width - 28f * d -> 1
                else -> 0
            }
            if (next == edgeDirection) return
            edgeDirection = next
            handler.removeCallbacks(edgeFlip)
            if (next != 0) handler.postDelayed(edgeFlip, 500L)
        }

        private fun cancelDrag() {
            dropBarStart = 0L
            edgeDirection = 0
            handler.removeCallbacks(edgeFlip)
            longPressTask?.let { handler.removeCallbacks(it) }
            longPressTask = null
            dragTile = null
            drawerDragApp = null
            folderDragSourceId = null
            hoverCell = null
        }

        private fun removeFolderApp(sourceId: String, pkg: String) {
            val folder = tiles.firstOrNull { it.id == sourceId } ?: return
            folder.folder.removeAll { it.first == pkg }

            when (folder.folder.size) {
                0 -> tiles.removeAll { it.id == sourceId }
                1 -> {
                    val remaining = folder.folder.first()
                    val replacement = HomeTile(
                        folder.id, folder.page, folder.col, folder.row,
                        remaining.first, remaining.second
                    )
                    tiles.removeAll { it.id == sourceId }
                    tiles += replacement
                }
                else -> if (folder.page >= 0) reflowForFolder(folder)
            }
            saveTiles()
        }

        private fun commitDrag() {
            val app = drawerDragApp
            val sourceId = folderDragSourceId
            val tile = dragTile
            val cell = hoverCell
            val dropX = dragX
            val dropY = dragY
            val dock = dockRect()

            cancelDrag()

            // Frames stay on the home grid, and apps can't be dropped into them.
            if (tile != null && isPhoto(tile) && dock.contains(dropX, dropY)) return
            if (cell != null && !dock.contains(dropX, dropY) && (tile == null || !isPhoto(tile)) &&
                tiles.any { isPhoto(it) && it.page == currentPage && cell in folderCells(it) }) return

            // Centre of a dock icon makes a folder; its edges keep the swap.
            if (dock.contains(dropX, dropY)) {
                val slotW = dock.width() / cols
                val slot = ((dropX - dock.left) / slotW).toInt().coerceIn(0, cols - 1)
                val target = tiles.firstOrNull { it.page == -1 && it.col == slot }
                val centred = kotlin.math.abs(dropX - (dock.left + (slot + 0.5f) * slotW)) < slotW * 0.3f
                if (target != null && centred && target.id != tile?.id && target.id != sourceId) {
                    val items = when {
                        app != null -> listOf(app)
                        tile == null -> return
                        tile.folder.isEmpty() -> listOf(tile.pkg to tile.label)
                        else -> tile.folder.toList()
                    }
                    if (target.folder.isEmpty()) target.folder += target.pkg to target.label
                    items.forEach { item ->
                        if (target.folder.none { it.first == item.first }) target.folder += item
                    }
                    if (target.folder.size > 1 && target.label == appMap[target.pkg]?.label) {
                        target.label = "Folder"
                    }
                    if (tile != null) tiles.removeAll { it.id == tile.id }
                    else if (sourceId != null && app != null) removeFolderApp(sourceId, app.first)
                    saveTiles()
                    return
                }
            }

            // Move an individual app out of a folder.
            if (app != null && sourceId != null) {
                val sourceFolder = tiles.firstOrNull { it.id == sourceId }
                    ?: return

                if (dock.contains(dropX, dropY)) {
                    val slot = ((dropX - dock.left) /
                        (dock.width() / cols)).toInt().coerceIn(0, cols - 1)

                    val occupied = tiles.firstOrNull {
                        it.page == -1 && it.col == slot
                    }

                    // Dropped back on its own folder: change nothing.
                    if (occupied?.id == sourceId) return

                    // Swap the displaced dock app(s) into the source folder.
                    if (occupied != null) {
                        val displaced = if (occupied.folder.isEmpty())
                            listOf(occupied.pkg to occupied.label) else occupied.folder.toList()
                        displaced.forEach { item ->
                            if (sourceFolder.folder.none { it.first == item.first }) sourceFolder.folder += item
                        }
                        tiles.removeAll { it.id == occupied.id }
                    }

                    removeFolderApp(sourceId, app.first)
                    tiles.removeAll { it.page == -1 && it.col == slot }
                    tiles += HomeTile(
                        "dock_${System.nanoTime()}", -1, slot, 0,
                        app.first, app.second
                    )
                    saveTiles()
                } else if (cell != null) {
                    removeFolderApp(sourceId, app.first)
                    placeOnGrid(app.first, app.second, currentPage, cell)
                }
                return
            }

            // Drawer app: drop into dock or home.
            if (app != null) {
                if (dock.contains(dropX, dropY)) {
                    val slot = ((dropX - dock.left) /
                        (dock.width() / cols)).toInt().coerceIn(0, cols - 1)
                    val occupied = tiles.firstOrNull {
                        it.page == -1 && it.col == slot
                    }
                    if (occupied != null) {
                        val freeCell = findFreeHomeCell(currentPage)
                        if (freeCell == null) {
                            Toast.makeText(context,
                                "No free home space to move the dock app",
                                Toast.LENGTH_SHORT).show()
                            return
                        }
                        val index = tiles.indexOfFirst { it.id == occupied.id }
                        if (index >= 0) {
                            tiles[index] = occupied.copy(
                                page = currentPage,
                                col = freeCell.first,
                                row = freeCell.second
                            )
                        }
                    }
                    tiles.removeAll { it.page == -1 && it.col == slot }
                    tiles += HomeTile("dock_${System.nanoTime()}", -1, slot, 0, app.first, app.second)
                    saveTiles()
                } else if (cell != null) {
                    placeOnGrid(app.first, app.second, currentPage, cell)
                }
                return
            }

            // Home or dock tile drag.
            if (tile != null) {
                if (dock.contains(dropX, dropY)) {
                    val slot = ((dropX - dock.left) /
                        (dock.width() / cols)).toInt().coerceIn(0, cols - 1)
                    val occupied = tiles.firstOrNull {
                        it.page == -1 && it.col == slot && it.id != tile.id
                    }
                    tiles.removeAll { it.id == tile.id }
                    if (occupied != null) {
                        tiles.removeAll { it.id == occupied.id }
                        tiles += occupied.copy(
                            page = tile.page,
                            col = tile.col,
                            row = if (tile.page == -1) 0 else tile.row
                        )
                    }
                    tiles.removeAll { it.page == -1 && it.col == slot }
                    tiles += tile.copy(page = -1, col = slot, row = 0)
                    saveTiles()
                    return
                }

                if (cell != null) {
                    val (sc, sr) = folderSpan(tile)
                    val col = cell.first.coerceIn(0, (cols - sc).coerceAtLeast(0))
                    val row = cell.second.coerceIn(0, (rows - sr).coerceAtLeast(0))
                    val movedTile = tile.copy(
                        page = currentPage, col = col, row = row
                    )
                    val target = tiles.firstOrNull {
                        it.id != tile.id && it.page == currentPage &&
                            (cell.first to cell.second) in folderCells(it)
                    }

                    tiles.removeAll { it.id == tile.id }
                    if (isPhoto(tile)) {
                        tiles += movedTile
                        if (!placeFolder(movedTile)) {
                            tiles.removeAll { it.id == tile.id }
                            tiles += tile
                        }
                    } else if (target == null) {
                        tiles += movedTile
                        if (movedTile.folder.size > 1) reflowForFolder(movedTile)
                    } else {
                        if (target.folder.isEmpty()) {
                            target.folder += target.pkg to target.label
                        }
                        val movedApps = if (tile.folder.isEmpty()) {
                            listOf(tile.pkg to tile.label)
                        } else {
                            tile.folder.toList()
                        }
                        movedApps.forEach { item ->
                            if (target.folder.none { it.first == item.first }) {
                                target.folder += item
                            }
                        }
                        if (target.label.isBlank() ||
                            target.label == appMap[target.pkg]?.label
                        ) target.label = "Folder"
                        reflowForFolder(target)
                    }
                    saveTiles()
                }
            }
        }

        private fun renameFolder(id: String) {
            val current = tiles.firstOrNull { it.id == id } ?: return
            val input = EditText(context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
                setText(current.label)
                selectAll()
            }
            AlertDialog.Builder(context)
                .setTitle("Rename folder")
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save") { _, _ ->
                    tiles.firstOrNull { it.id == id }?.let {
                        it.label = input.text.toString().trim().ifBlank { "Folder" }
                        saveTiles()
                        invalidate()
                    }
                }
                .show()
        }

        private fun findFreeHomeCell(page: Int): Pair<Int, Int>? {
            val occupied = tiles.filter { it.page == page }.flatMap { folderCells(it) }.toSet()
            for (row in 0 until rows) {
                for (col in 0 until cols) {
                    if ((col to row) !in occupied) return col to row
                }
            }
            return null
        }

        private fun placeOnGrid(pkg: String, label: String, page: Int, cell: Pair<Int, Int>?) {
            val (c, r) = cell ?: return
            val existing = tiles.firstOrNull {
                it.page == page && (c to r) in folderCells(it)
            }
            if (existing == null) {
                tiles += HomeTile("tile_${System.nanoTime()}", page, c, r, pkg, label)
            } else if (existing.pkg != pkg && existing.folder.none { it.first == pkg }) {
                if (existing.folder.isEmpty()) existing.folder += existing.pkg to existing.label
                if (existing.label.isBlank() || existing.label == appMap[existing.pkg]?.label) {
                    existing.label = "Folder"
                }
                existing.folder += pkg to label
                reflowForFolder(existing)
            }
            saveTiles()
        }


        private fun customPromptPanel(): RectF {
            val w = minOf(width - 40f * d, 340f * d)
            val h = 190f * d
            return RectF(
                (width - w) / 2f, (height - h) / 2f,
                (width + w) / 2f, (height + h) / 2f
            )
        }

        private fun showCustomisationPrompt() {
            try {
                val snapshot = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                draw(Canvas(snapshot))
                val small = Bitmap.createScaledBitmap(
                    snapshot,
                    (width / 12).coerceAtLeast(1),
                    (height / 12).coerceAtLeast(1),
                    true
                )
                snapshot.recycle()
                customPromptBitmap?.recycle()
                customPromptBitmap = small
            } catch (_: Exception) {
                customPromptBitmap = null
            }
            promptPressed = false
            customPromptOpen = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            invalidate()
        }

        private fun drawCustomisationPrompt(c: Canvas) {
            customPromptBitmap?.let {
                p.style = Paint.Style.FILL
                p.alpha = 255
                p.isFilterBitmap = true
                c.drawBitmap(it, null,
                    RectF(0f, 0f, width.toFloat(), height.toFloat()), p)
            }

            p.style = Paint.Style.FILL
            p.color = Color.argb(145, 5, 9, 20)
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)

            val panel = customPromptPanel()
            p.color = Color.argb(95, 225, 235, 255)
            c.drawRoundRect(panel, 28f * d, 28f * d, p)

            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.2f * d
            p.color = Color.argb(125, 255, 255, 255)
            c.drawRoundRect(panel, 28f * d, 28f * d, p)
            p.style = Paint.Style.FILL

            p.textAlign = Paint.Align.CENTER
            p.typeface = android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL)
            p.textSize = 20f * sd
            p.color = Color.WHITE
            c.drawText("Open Pixit Customisation",
                panel.centerX(), panel.top + 65f * d, p)


            val gap = 12f * d
            val bw = (panel.width() - 48f * d - gap) / 2f
            val bh = 44f * d
            val left = panel.left + 24f * d
            val top = panel.bottom - 24f * d - bh
            val close = RectF(left, top, left + bw, top + bh)
            val open = RectF(close.right + gap, top,
                close.right + gap + bw, top + bh)

            p.color = Color.argb(65, 255, 255, 255)
            c.drawRoundRect(close, 16f * d, 16f * d, p)
            p.color = Color.argb(125, 255, 255, 255)
            c.drawRoundRect(open, 16f * d, 16f * d, p)

            p.style = Paint.Style.STROKE
            p.color = Color.argb(110, 255, 255, 255)
            c.drawRoundRect(close, 16f * d, 16f * d, p)
            c.drawRoundRect(open, 16f * d, 16f * d, p)
            p.style = Paint.Style.FILL

            p.textSize = 14f * sd
            p.color = Color.WHITE
            c.drawText("Close", close.centerX(), close.centerY() + 5f * sd, p)
            c.drawText("Open", open.centerX(), open.centerY() + 5f * sd, p)
        }

        private fun customisationSafeTop(): Float {
            val insets = rootWindowInsets
            val insetTop = if (android.os.Build.VERSION.SDK_INT >= 30) {
                insets?.getInsets(
                    android.view.WindowInsets.Type.statusBars() or
                    android.view.WindowInsets.Type.displayCutout()
                )?.top ?: 0
            } else {
                @Suppress("DEPRECATION")
                insets?.stableInsetTop ?: 0
            }
            return max(paddingTop, insetTop).toFloat()
        }

        private fun maxCustomisationScroll(): Float {
            val contentBottom = customisationSafeTop() + 88f * d + 1347f * d
            val visibleBottom = height - 24f * d
            return (contentBottom - visibleBottom).coerceAtLeast(0f)
        }

        private fun customisationControlRects(): Map<String, RectF> {
            val left = sidePad()
            val right = width - sidePad()
            val top = customisationSafeTop() + 88f * d
            val widgetEngine = RectF(left, top, right, top + 100f * d)
            val wallpaper = RectF(left, top + 112f * d, right, top + 224f * d)
            val columns = RectF(left, top + 535f * d, right, top + 647f * d)
            val labels = RectF(left, top + 659f * d, right, top + 745f * d)

            return mapOf(
                "widgetEngine" to widgetEngine,
                "wallpaper" to wallpaper,
                "changeWallpaper" to RectF(right - 142f * d, top + 134f * d,
                    right - 14f * d, top + 176f * d),
                "blurSwitch" to RectF(right - 76f * d, top + 182f * d,
                    right - 18f * d, top + 216f * d),

                "iconPanel" to RectF(left, top + 236f * d, right, top + 494f * d),
                "iconPackButton" to RectF(right - 142f * d, top + 453f * d, right - 12f * d, top + 485f * d),
                "sizeMinus" to RectF(right - 132f * d, top + 281f * d,
                    right - 96f * d, top + 313f * d),
                "sizePlus" to RectF(right - 48f * d, top + 281f * d,
                    right - 12f * d, top + 313f * d),
                "shapeButton" to RectF(right - 142f * d, top + 324f * d,
                    right - 12f * d, top + 356f * d),
                "spacingMinus" to RectF(right - 132f * d, top + 367f * d,
                    right - 96f * d, top + 399f * d),
                "spacingPlus" to RectF(right - 48f * d, top + 367f * d,
                    right - 12f * d, top + 399f * d),
                "labelMinus" to RectF(right - 132f * d, top + 410f * d,
                    right - 96f * d, top + 442f * d),
                "labelPlus" to RectF(right - 48f * d, top + 410f * d,
                    right - 12f * d, top + 442f * d),

                "columns" to columns,
                "minus" to RectF(right - 132f * d, columns.top + 51f * d,
                    right - 96f * d, columns.top + 91f * d),
                "plus" to RectF(right - 48f * d, columns.top + 51f * d,
                    right - 12f * d, columns.top + 91f * d),
                "labels" to labels,
                "drawerMinus" to RectF(right - 132f * d, top + 757f * d, right - 96f * d, top + 793f * d),
                "drawerPlus" to RectF(right - 48f * d, top + 757f * d, right - 12f * d, top + 793f * d),
                "folderCard" to RectF(left, top + 809f * d, right, top + 873f * d),
                "hiddenCard" to RectF(left, top + 885f * d, right, top + 949f * d),
                "defaultCard" to RectF(left, top + 961f * d, right, top + 1025f * d),
                "dockCard" to RectF(left, top + 1037f * d, right, top + 1101f * d),
                "photoCard" to RectF(left, top + 1113f * d, right, top + 1177f * d),
                "petCard" to RectF(left, top + 1189f * d, right, top + 1253f * d),
                "backupCard" to RectF(left, top + 1265f * d, right, top + 1329f * d),
                "labelsSwitch" to RectF(right - 76f * d, labels.top + 25f * d,
                    right - 18f * d, labels.top + 61f * d)
            )
        }

        /** Back, back up, restore, reset. */
        private fun backupRows(top: Float): List<RectF> {
            val left = sidePad()
            val right = width - sidePad()
            return listOf(RectF(left, top, left + 90f * d, top + 48f * d)) +
                (0..2).map { RectF(left, top + (88f + it * 76f) * d, right, top + (152f + it * 76f) * d) }
        }

        private fun drawBackupPage(c: Canvas, top: Float) {
            p.shader = null
            p.style = Paint.Style.FILL
            p.color = Color.argb(75, 8, 12, 25)
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
            val rows = backupRows(top)
            p.textAlign = Paint.Align.LEFT
            p.color = Color.WHITE
            p.textSize = 15f * sd
            c.drawText("‹  Back", rows[0].left + 4f * d, rows[0].centerY() + 5f * sd, p)
            p.textAlign = Paint.Align.CENTER
            p.textSize = 20f * sd
            c.drawText("Backup & reset", width / 2f, rows[0].centerY() + 7f * sd, p)
            listOf("Back up layout", "Restore layout", "Reset to default").forEachIndexed { index, name ->
                val card = rows[index + 1]
                drawLiquidGlass(c, card, 23f * d, 0.94f)
                p.textAlign = Paint.Align.LEFT
                p.textSize = 15f * sd
                p.color = if (index == 2) Color.rgb(255, 138, 128) else Color.WHITE
                c.drawText(name, card.left + 18f * d, card.centerY() + 5f * sd, p)
            }
        }

        private fun confirmReset() {
            android.app.AlertDialog.Builder(context)
                .setTitle("Reset Pixit?")
                .setMessage("Home layout, folders, dock, hidden apps, pets, frames and all customisation return to default. This cannot be undone. Your wallpaper stays.")
                .setPositiveButton("Reset") { _, _ ->
                    prefs.edit().clear().commit()
                    this@MainActivity.recreate()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        private fun chooseIconPack() {
            val packs = IconPack.installed(context)
            val names = listOf("System icons") + packs.map { it.second }
            val current = prefs.getString("icon_pack", null)
            val checked = packs.indexOfFirst { it.first == current } + 1
            android.app.AlertDialog.Builder(context)
                .setTitle(if (packs.isEmpty()) "No icon packs installed" else "Icon pack")
                .setSingleChoiceItems(names.toTypedArray(), checked) { dialog, which ->
                    prefs.edit().apply {
                        if (which == 0) remove("icon_pack") else putString("icon_pack", packs[which - 1].first)
                    }.apply()
                    dialog.dismiss()
                    refreshApps()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        private fun applyColumnCount(next: Int) {
            val target = next.coerceIn(3, 5)
            if (target == cols) return
            val before = tiles.map { it.copy() }
            val oldCols = cols
            cols = target
            val dock = before.filter { it.page == -1 }.sortedBy { it.col }
            val ordered = before.filter { it.page >= 0 }
                .sortedWith(compareBy<HomeTile> { it.page }.thenBy { it.row }.thenBy { it.col }) + dock.drop(target)
            tiles.clear()
            dock.take(target).forEachIndexed { index, tile -> tiles.add(tile.copy(col = index, row = 0)) }
            for (tile in ordered) {
                val spot = firstSpot(tile)
                if (spot == null) {
                    cols = oldCols
                    tiles.clear()
                    tiles.addAll(before)
                    Toast.makeText(context, "Not enough room for $target columns. Remove some icons first.", Toast.LENGTH_LONG).show()
                    invalidate()
                    return
                }
                tiles.add(spot)
            }
            prefs.edit().putInt("cols", cols).apply()
            saveTiles()
            invalidate()
        }

        private fun firstSpot(tile: HomeTile): HomeTile? {
            val (w, h) = folderSpan(tile.copy(page = 0))
            val taken = tiles.filter { it.page >= 0 }.map { it.page to folderCells(it) }
            for (page in 0 until pages) for (r in 0..(rows - h)) for (c in 0..(cols - w)) {
                val candidate = tile.copy(page = page, col = c, row = r)
                val cells = folderCells(candidate)
                if (taken.none { it.first == page && it.second.any { cell -> cell in cells } }) return candidate
            }
            return null
        }

        private fun drawCustomisationPage(c: Canvas) {
            val customTop = customisationSafeTop()
            if (widgetEnginePage) {
                widget.drawEditor(c, width, height, customTop, bottomInset(), sidePad())
                return
            }
            if (petPage) {
                pets.drawSettings(c, width, height, customTop, sidePad())
                return
            }
            if (dockPage) {
                dockStyle.drawSettings(c, width, height, customTop, sidePad())
                return
            }
            if (folderPage) {
                folders.drawSettings(c, width, height, customTop, sidePad())
                return
            }
            if (backupPage) {
                drawBackupPage(c, customTop)
                return
            }
            p.shader = null
            p.style = Paint.Style.FILL
            p.alpha = 255
            p.color = Color.argb(75, 8, 12, 25)
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)

            p.textAlign = Paint.Align.CENTER
            p.typeface = android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL
            )
            p.textSize = 24f * sd
            p.color = Color.WHITE
            c.drawText("Pixit Customisation", width / 2f, customTop + 39f * d, p)

            p.typeface = android.graphics.Typeface.create(
                "sans-serif", android.graphics.Typeface.NORMAL
            )
            p.textSize = 13f * sd
            p.color = Color.argb(205, 230, 237, 250)
            c.drawText("Make your home screen yours", width / 2f,
                customTop + 62f * d, p)

            c.save()
            c.clipRect(0f, customTop + 76f * d, width.toFloat(),
                (height - 18f * d).coerceAtLeast(customTop + 77f * d))
            c.translate(0f, -customisationScroll)
            val r = customisationControlRects()

            r["columns"]?.let { card ->
                drawLiquidGlass(c, card, 23f * d, 0.92f)
                p.textAlign = Paint.Align.LEFT
                p.textSize = 16f * sd
                p.color = Color.WHITE
                c.drawText("Home screen columns", card.left + 18f * d,
                    card.top + 34f * d, p)
                p.textSize = 12f * sd
                p.color = Color.argb(190, 225, 233, 247)
                c.drawText("Choose your app grid width", card.left + 18f * d,
                    card.top + 57f * d, p)

                val minus = r["minus"]!!
                val plus = r["plus"]!!
                p.color = Color.argb(65, 255, 255, 255)
                c.drawRoundRect(minus, 12f * d, 12f * d, p)
                c.drawRoundRect(plus, 12f * d, 12f * d, p)
                p.textAlign = Paint.Align.CENTER
                p.textSize = 23f * sd
                p.color = Color.WHITE
                c.drawText("−", minus.centerX(), minus.centerY() + 8f * sd, p)
                c.drawText("+", plus.centerX(), plus.centerY() + 8f * sd, p)
                p.textSize = 17f * sd
                p.typeface = android.graphics.Typeface.DEFAULT_BOLD
                c.drawText(cols.toString(),
                    (minus.right + plus.left) / 2f,
                    minus.centerY() + 6f * sd, p)
                p.typeface = android.graphics.Typeface.DEFAULT
            }

            fun drawSwitch(rect: RectF, enabled: Boolean) {
                p.color = if (enabled) Color.argb(210, 110, 190, 255)
                    else Color.argb(100, 220, 225, 238)
                c.drawRoundRect(rect, rect.height() / 2f,
                    rect.height() / 2f, p)
                val radius = rect.height() * 0.36f
                val cx = if (enabled) rect.right - rect.height() / 2f
                    else rect.left + rect.height() / 2f
                p.color = Color.WHITE
                c.drawCircle(cx, rect.centerY(), radius, p)
            }

            listOf("folderCard" to "Folders  ›", "hiddenCard" to "Hidden apps  ›", "defaultCard" to "Set as default launcher  ›", "dockCard" to "Dock shape and glass  ›", "photoCard" to "Add photo frame  +", "petCard" to "Dock pets  ›", "backupCard" to "Backup & reset  ›").forEach { (key, name) ->
                r[key]?.let { card ->
                    drawLiquidGlass(c, card, 23f * d, 0.94f)
                    p.textAlign = Paint.Align.LEFT; p.textSize = 15f * sd; p.color = Color.WHITE
                    c.drawText(name, card.left + 18f * d, card.centerY() + 5f * sd, p)
                }
            }
            r["drawerMinus"]?.let { minus ->
                val plus = r["drawerPlus"]!!
                p.color = Color.argb(60, 255, 255, 255)
                c.drawRoundRect(minus, 10f * d, 10f * d, p)
                c.drawRoundRect(plus, 10f * d, 10f * d, p)
                p.color = Color.WHITE; p.textAlign = Paint.Align.LEFT; p.textSize = 14f * sd
                c.drawText("Drawer transparency", sidePad() + 4f * d, minus.centerY() + 5f * sd, p)
                p.textAlign = Paint.Align.CENTER
                c.drawText("−", minus.centerX(), minus.centerY() + 5f * sd, p)
                c.drawText("+", plus.centerX(), plus.centerY() + 5f * sd, p)
                p.textSize = 11f * sd
                c.drawText("${100 - drawerOpacity}%", (minus.right + plus.left) / 2f, minus.centerY() + 4f * sd, p)
            }

            r["widgetEngine"]?.let { card ->
                drawLiquidGlass(c, card, 23f * d, 0.94f)
                p.textAlign = Paint.Align.LEFT
                p.textSize = 16f * sd
                p.color = Color.WHITE
                c.drawText("Pixit WidgetEngine", card.left + 18f * d,
                    card.top + 34f * d, p)
                p.textSize = 12f * sd
                p.color = Color.argb(190, 225, 233, 247)
                c.drawText("Style, layout and content", card.left + 18f * d,
                    card.top + 59f * d, p)
                p.textAlign = Paint.Align.RIGHT
                p.textSize = 23f * sd
                p.color = Color.argb(220, 240, 245, 255)
                c.drawText("›", card.right - 18f * d, card.centerY() + 8f * sd, p)
            }

            r["wallpaper"]?.let { card ->
                drawLiquidGlass(c, card, 23f * d, 0.94f)
                p.textAlign = Paint.Align.LEFT
                p.textSize = 16f * sd
                p.color = Color.WHITE
                c.drawText("Wallpaper", card.left + 18f * d,
                    card.top + 29f * d, p)

                p.textSize = 12f * sd
                p.color = Color.argb(190, 225, 233, 247)
                c.drawText("Choose your wallpaper",
                    card.left + 18f * d, card.top + 51f * d, p)

                val change = r["changeWallpaper"]!!
                p.color = Color.argb(75, 255, 255, 255)
                c.drawRoundRect(change, 12f * d, 12f * d, p)
                p.textAlign = Paint.Align.CENTER
                p.textSize = 12f * sd
                p.color = Color.WHITE
                c.drawText("Change", change.centerX(),
                    change.centerY() + 4f * sd, p)

                p.textAlign = Paint.Align.LEFT
                p.textSize = 11f * sd
                p.color = Color.argb(190, 225, 233, 247)
                c.drawText("Wallpaper blur", card.left + 18f * d,
                    card.top + 91f * d, p)
                drawSwitch(r["blurSwitch"]!!, customBlurEnabled)
            }

            r["iconPanel"]?.let { card ->
                drawLiquidGlass(c, card, 23f * d, 0.94f)
                p.textAlign = Paint.Align.LEFT
                p.textSize = 16f * sd
                p.color = Color.WHITE
                c.drawText("Icon appearance", card.left + 18f * d, card.top + 29f * d, p)

                p.textSize = 12f * sd
                p.color = Color.argb(205, 230, 237, 250)
                c.drawText("Icon size", card.left + 18f * d, card.top + 66f * d, p)
                c.drawText("Icon shape", card.left + 18f * d, card.top + 109f * d, p)
                c.drawText("Icon spacing", card.left + 18f * d, card.top + 152f * d, p)
                c.drawText("Label text size", card.left + 18f * d, card.top + 195f * d, p)
                c.drawText("Icon pack", card.left + 18f * d, card.top + 238f * d, p)

                fun drawAdjust(minusKey: String, plusKey: String, value: String) {
                    val minus = r[minusKey]!!
                    val plus = r[plusKey]!!
                    p.color = Color.argb(65, 255, 255, 255)
                    c.drawRoundRect(minus, 10f * d, 10f * d, p)
                    c.drawRoundRect(plus, 10f * d, 10f * d, p)
                    p.textAlign = Paint.Align.CENTER
                    p.textSize = 19f * sd
                    p.color = Color.WHITE
                    c.drawText("−", minus.centerX(), minus.centerY() + 6f * sd, p)
                    c.drawText("+", plus.centerX(), plus.centerY() + 6f * sd, p)
                    p.textSize = 12f * sd
                    c.drawText(value, (minus.right + plus.left) / 2f,
                        minus.centerY() + 4f * sd, p)
                }

                drawAdjust("sizeMinus", "sizePlus", "${(iconScale * 100).toInt()}%")
                drawAdjust("spacingMinus", "spacingPlus", "${iconSpacing} dp")
                drawAdjust("labelMinus", "labelPlus", "${(labelScale * 100).toInt()}%")

                val shape = r["shapeButton"]!!
                p.color = Color.argb(75, 255, 255, 255)
                c.drawRoundRect(shape, 11f * d, 11f * d, p)
                p.textAlign = Paint.Align.CENTER
                p.textSize = 12f * sd
                p.color = Color.WHITE
                c.drawText(iconShape, shape.centerX(), shape.centerY() + 4f * sd, p)

                val packButton = r["iconPackButton"]!!
                p.color = Color.argb(75, 255, 255, 255)
                c.drawRoundRect(packButton, 11f * d, 11f * d, p)
                p.color = Color.WHITE
                val packName = prefs.getString("icon_pack", null)?.let { id ->
                    runCatching { packageManager.getApplicationInfo(id, 0).loadLabel(packageManager).toString() }.getOrNull()
                } ?: "System"
                val shown = if (packName.length > 16) packName.take(15) + "…" else packName
                c.drawText(shown, packButton.centerX(), packButton.centerY() + 4f * sd, p)
            }

            p.textAlign = Paint.Align.CENTER
            p.textSize = 11f * sd
            p.color = Color.argb(155, 225, 233, 247)
            p.textAlign = Paint.Align.LEFT
            p.typeface = android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL
            )
            p.textSize = 13f * sd
            p.color = Color.argb(220, 235, 240, 255)
            c.drawText("Home Screen", sidePad() + 4f * d,
                customTop + 621f * d, p)

            r["labels"]?.let { card ->
                drawLiquidGlass(c, card, 23f * d, 0.92f)
                p.textAlign = Paint.Align.LEFT
                p.textSize = 16f * sd
                p.color = Color.WHITE
                c.drawText("Icon labels", card.left + 18f * d,
                    card.top + 37f * d, p)
                p.textSize = 12f * sd
                p.color = Color.argb(190, 225, 233, 247)
                c.drawText("Show app names below icons",
                    card.left + 18f * d, card.top + 60f * d, p)
                drawSwitch(r["labelsSwitch"]!!, showLabels)
            }

            p.typeface = android.graphics.Typeface.DEFAULT
            c.restore()

            val maxScroll = maxCustomisationScroll()
            if (maxScroll > 0f) {
                val trackTop = customTop + 82f * d
                val trackBottom = height - 26f * d
                val trackHeight = trackBottom - trackTop
                val thumbHeight = (trackHeight * trackHeight /
                    (trackHeight + maxScroll)).coerceAtLeast(28f * d)
                val thumbTop = trackTop +
                    (trackHeight - thumbHeight) * (customisationScroll / maxScroll)
                p.color = Color.argb(45, 255, 255, 255)
                c.drawRoundRect(width - 5f * d, trackTop, width - 2f * d,
                    trackBottom, 2f * d, 2f * d, p)
                p.color = Color.argb(180, 235, 240, 250)
                c.drawRoundRect(width - 5f * d, thumbTop, width - 2f * d,
                    thumbTop + thumbHeight, 2f * d, 2f * d, p)
            }
        }

        private fun openInlineSearch() {
            searchFocused = true
            isFocusableInTouchMode = true
            requestFocus()
            invalidate()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
        }

        override fun onCheckIsTextEditor(): Boolean {
            return drawerOpen && searchFocused
        }

        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
            if (!drawerOpen || !searchFocused) return null

            outAttrs.inputType = InputType.TYPE_CLASS_TEXT
            outAttrs.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI

            return object : BaseInputConnection(this, true) {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    if (searchComposingLength > 0) {
                        drawerQuery = drawerQuery.dropLast(searchComposingLength)
                    }
                    val value = text?.toString().orEmpty()
                    drawerQuery += value
                    searchComposingLength = value.length
                    drawerScroll = 0
                    invalidate()
                    return true
                }

                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    if (searchComposingLength > 0) {
                        drawerQuery = drawerQuery.dropLast(searchComposingLength)
                        searchComposingLength = 0
                    }
                    drawerQuery += text?.toString().orEmpty()
                    drawerScroll = 0
                    invalidate()
                    return true
                }

                override fun finishComposingText(): Boolean {
                    searchComposingLength = 0
                    return true
                }

                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                    if (searchComposingLength > 0) {
                        drawerQuery = drawerQuery.dropLast(searchComposingLength)
                        searchComposingLength = 0
                    }
                    if (beforeLength > 0) {
                        drawerQuery = drawerQuery.dropLast(
                            beforeLength.coerceAtMost(drawerQuery.length)
                        )
                    }
                    drawerScroll = 0
                    invalidate()
                    return true
                }

                override fun performEditorAction(actionCode: Int): Boolean {
                    submitSearch()
                    return true
                }

                override fun sendKeyEvent(event: KeyEvent): Boolean {
                    if (event.action != KeyEvent.ACTION_DOWN) return true
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DEL -> {
                            if (searchComposingLength > 0) {
                                drawerQuery = drawerQuery.dropLast(searchComposingLength)
                                searchComposingLength = 0
                            } else if (drawerQuery.isNotEmpty()) {
                                drawerQuery = drawerQuery.dropLast(1)
                            }
                            drawerScroll = 0
                            invalidate()
                            return true
                        }
                        KeyEvent.KEYCODE_ENTER -> {
                            submitSearch()
                            return true
                        }
                    }
                    return super.sendKeyEvent(event)
                }
            }
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (customisationPage && widgetEnginePage) {
                if (!widget.onEditorTouch(ev)) widgetEnginePage = false
                invalidate()
                return true
            }
            if (customisationPage && petPage) {
                if (!pets.onSettingsTouch(ev, customisationSafeTop())) petPage = false
                invalidate()
                return true
            }
            if (customisationPage && dockPage) {
                if (!dockStyle.onSettingsTouch(ev, customisationSafeTop())) dockPage = false
                invalidate()
                return true
            }
            if (customisationPage && backupPage) {
                if (ev.actionMasked == MotionEvent.ACTION_UP) {
                    val rows = backupRows(customisationSafeTop())
                    when {
                        rows[0].contains(ev.x, ev.y) -> backupPage = false
                        rows[1].contains(ev.x, ev.y) -> pickBackupFile(true)
                        rows[2].contains(ev.x, ev.y) -> pickBackupFile(false)
                        rows[3].contains(ev.x, ev.y) -> confirmReset()
                    }
                    invalidate()
                }
                return true
            }
            if (customisationPage && folderPage) {
                if (!folders.onSettingsTouch(ev, customisationSafeTop())) folderPage = false
                invalidate()
                return true
            }
            if (customisationPage) {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        customTouchStartY = ev.y
                        customTouchLastY = ev.y
                        customTouchMoved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val totalDy = ev.y - customTouchStartY
                        if (kotlin.math.abs(totalDy) > 7f * d) customTouchMoved = true
                        if (customTouchMoved) {
                            customisationScroll = (customisationScroll -
                                (ev.y - customTouchLastY)).coerceIn(
                                    0f, maxCustomisationScroll()
                                )
                            customTouchLastY = ev.y
                            invalidate()
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!customTouchMoved) {
                            val contentY = ev.y + customisationScroll
                            val controls = customisationControlRects()
                            when {
                                controls["widgetEngine"]!!.contains(ev.x, contentY) -> {
                                    widgetEnginePage = true
                                    widget.openEditor()
                                    invalidate()
                                }
                                controls["photoCard"]!!.contains(ev.x, contentY) -> addPhotoFrame()
                                controls["petCard"]!!.contains(ev.x, contentY) -> {
                                    petPage = true
                                    invalidate()
                                }
                                controls["dockCard"]!!.contains(ev.x, contentY) -> {
                                    dockPage = true
                                    dockStyle.openSettings()
                                    invalidate()
                                }
                                controls["folderCard"]!!.contains(ev.x, contentY) -> {
                                    folderPage = true
                                    folders.openSettings()
                                    invalidate()
                                }
                                controls["hiddenCard"]!!.contains(ev.x, contentY) -> chooseHiddenApps()
                                controls["backupCard"]!!.contains(ev.x, contentY) -> {
                                    backupPage = true
                                    invalidate()
                                }
                                controls["iconPackButton"]!!.contains(ev.x, contentY) -> chooseIconPack()
                                controls["defaultCard"]!!.contains(ev.x, contentY) -> runCatching {
                                    context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
                                }
                                controls["drawerMinus"]!!.contains(ev.x, contentY) || controls["drawerPlus"]!!.contains(ev.x, contentY) -> {
                                    val step = if (controls["drawerPlus"]!!.contains(ev.x, contentY)) -10 else 10
                                    drawerOpacity = (drawerOpacity + step).coerceIn(0, 100)
                                    prefs.edit().putInt("drawer_opacity", drawerOpacity).apply()
                                    invalidate()
                                }
                                controls["changeWallpaper"]!!.contains(ev.x, contentY) ->
                                    (this@MainActivity).openWallpaperPicker()
                                controls["minus"]!!.contains(ev.x, contentY) ->
                                    applyColumnCount(cols - 1)
                                controls["plus"]!!.contains(ev.x, contentY) ->
                                    applyColumnCount(cols + 1)
                                controls["labelsSwitch"]!!.contains(ev.x, contentY) -> {
                                    showLabels = !showLabels
                                    prefs.edit().putBoolean("show_labels", showLabels).apply()
                                    invalidate()
                                }
                                controls["sizeMinus"]!!.contains(ev.x, contentY) -> {
                                    iconScale = (iconScale - 0.1f).coerceAtLeast(0.8f)
                                    prefs.edit().putFloat("icon_scale", iconScale).apply()
                                    invalidate()
                                }
                                controls["sizePlus"]!!.contains(ev.x, contentY) -> {
                                    iconScale = (iconScale + 0.1f).coerceAtMost(1.4f)
                                    prefs.edit().putFloat("icon_scale", iconScale).apply()
                                    invalidate()
                                }
                                controls["shapeButton"]!!.contains(ev.x, contentY) -> {
                                    val shapes = listOf("Original", "Rounded", "Circle", "Squircle")
                                    iconShape = shapes[(shapes.indexOf(iconShape) + 1) % shapes.size]
                                    prefs.edit().putString("icon_shape", iconShape).apply()
                                    invalidate()
                                }
                                controls["spacingMinus"]!!.contains(ev.x, contentY) -> {
                                    iconSpacing = (iconSpacing - 1).coerceAtLeast(0)
                                    prefs.edit().putInt("icon_spacing", iconSpacing).apply()
                                    invalidate()
                                }
                                controls["spacingPlus"]!!.contains(ev.x, contentY) -> {
                                    iconSpacing = (iconSpacing + 1).coerceAtMost(8)
                                    prefs.edit().putInt("icon_spacing", iconSpacing).apply()
                                    invalidate()
                                }
                                controls["labelMinus"]!!.contains(ev.x, contentY) -> {
                                    labelScale = (labelScale - 0.1f).coerceAtLeast(0.8f)
                                    prefs.edit().putFloat("label_scale", labelScale).apply()
                                    invalidate()
                                }
                                controls["labelPlus"]!!.contains(ev.x, contentY) -> {
                                    labelScale = (labelScale + 0.1f).coerceAtMost(1.4f)
                                    prefs.edit().putFloat("label_scale", labelScale).apply()
                                    invalidate()
                                }
                                controls["blurSwitch"]!!.contains(ev.x, contentY) -> {
                                    customBlurEnabled = !customBlurEnabled
                                    prefs.edit().putBoolean("custom_blur", customBlurEnabled).apply()
                                    (this@MainActivity).setCustomisationBlur(customBlurEnabled)
                                    invalidate()
                                }
                            }
                        }
                        customTouchMoved = false
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        customTouchMoved = false
                        return true
                    }
                }
                return true
            }

            if (customPromptOpen) {
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) promptPressed = true
                if (promptPressed && ev.actionMasked == MotionEvent.ACTION_UP) {
                    val panel = customPromptPanel()
                    val gap = 12f * d
                    val bw = (panel.width() - 48f * d - gap) / 2f
                    val bh = 44f * d
                    val left = panel.left + 24f * d
                    val top = panel.bottom - 24f * d - bh
                    val close = RectF(left, top, left + bw, top + bh)
                    val open = RectF(close.right + gap, top,
                        close.right + gap + bw, top + bh)

                    if (close.contains(ev.x, ev.y)) {
                        customPromptOpen = false
                        customPromptBitmap?.recycle()
                        customPromptBitmap = null
                    } else if (open.contains(ev.x, ev.y)) {
                        customPromptOpen = false
                        customisationPage = true
                        widgetEnginePage = false
                        customisationScroll = 0f
                        post {
                            if (customisationPage) {
                                (this@MainActivity).setCustomisationBlur(customBlurEnabled)
                                invalidate()
                            }
                        }
                        customPromptBitmap?.recycle()
                        customPromptBitmap = null
                    }
                    invalidate()
                }
                return true
            }
            if (folders.isOpen) return folders.onTouch(ev)
            if (petTouch) {
                pets.touch(ev)
                if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) petTouch = false
                return true
            }
            if (ev.actionMasked == MotionEvent.ACTION_DOWN && !customisationPage && !customPromptOpen &&
                !drawerOpen && editId == null && pets.grab(ev.x, ev.y)) {
                petTouch = true
                return true
            }
            if (ignoreTouch) {
                if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) ignoreTouch = false
                return true
            }
            val g = gridRect(); val pill = pillRect(); val dock = dockRect()
            if (velocity == null) velocity = VelocityTracker.obtain(); velocity?.addMovement(ev)
            
when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    scroller.forceFinished(true); downX = ev.x; downY = ev.y; lastY = ev.y; downScroll = drawerScroll; moved = false
                    if (motion.running) {
                        motion.begin(ev.y)
                        moved = true
                        return true
                    }
                    if (!drawerOpen) {
                        val editing = tiles.firstOrNull { it.id == editId && it.page == currentPage }
                        editId = null
                        if (editing != null) {
                            val card = folders.card(tileBounds(g, editing), editing.folderMode, showLabels)
                            val picked = folders.toolbarMode(ev.x, ev.y)
                            val onHandle = folders.onHandle(card, ev.x, ev.y)
                            if (picked != null || onHandle) {
                                editId = editing.id
                                if (picked != null) {
                                    setFolderMode(editing.id, picked)
                                    ignoreTouch = true
                                } else {
                                    resizeId = editing.id
                                    resizeMode = editing.folderMode
                                    resizeSnapshot = tiles.map { it.copy() }
                                }
                                return true
                            }
                            invalidate()
                            if (!card.contains(ev.x, ev.y)) {
                                ignoreTouch = true
                                return true
                            }
                        }
                        longPressTask = Runnable {
                            if (moved) return@Runnable
                            // Use the saved down coordinates: MotionEvent may be recycled
                            // by the time this delayed callback runs.
                            val target = hitTile(downX, downY) ?: if (dock.contains(downX, downY)) {
                                val slot = ((downX - dock.left) /
                                    (dock.width() / cols)).toInt().coerceIn(0, cols - 1)
                                tiles.firstOrNull { it.page == -1 && it.col == slot }
                            } else null
                            if (target != null) {
                                // Start a real home/dock drag after the long press.
                                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                dragTile = target
                                dragX = downX
                                dragY = downY
                                hoverCell = null
                                invalidate()
                            } else if (!pill.contains(downX, downY) && !dock.contains(downX, downY)) {
                                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                showCustomisationPrompt()
                            }
                        }
                        handler.postDelayed(longPressTask!!, 360L)
                    } else {
                        longPressTask = Runnable {
                            if (moved) return@Runnable
                            val recentPkgs = prefs.getString("recent_apps", "").orEmpty()
                                .split("|").filter { it.isNotBlank() && it !in hiddenApps() }.take(4)
                            val list = drawerList()
                            val col = ((downX - sidePad()) / drawerCellW()).toInt()
                            val row = ((downY - drawerGridTop() + drawerScroll) / drawerCellH()).toInt()
                            val app = if (
                                downX >= sidePad() &&
                                downX <= width - sidePad() &&
                                downY >= drawerGridTop()
                            ) list.getOrNull(row * cols + col) else null

                            if (app != null) {
                                // Drawer long press opens the action menu; ACTION_UP
                                // must not fall through and launch the touched app.
                                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                drawerDragApp = app.pkg to app.label
                                folderDragSourceId = null
                                dragX = downX
                                dragY = downY
                                hoverCell = null
                                invalidate()
                            }
                        }
                        handler.postDelayed(longPressTask!!, 360L)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.y - lastY; lastY = ev.y
                    if (hypot(ev.x - downX, ev.y - downY) > 16f * d) { moved = true; longPressTask?.let { handler.removeCallbacks(it) } }
                    if (resizeId != null) {
                        if (moved) dragResize(ev.x - downX, ev.y - downY, g)
                        return true
                    }
                    val totalX = ev.x - downX
                    val totalY = ev.y - downY
                    if (!motion.dragging && moved && dragTile == null && drawerDragApp == null && abs(totalY) > abs(totalX)) {
                        if (!drawerOpen && totalY < 0f) {
                            drawerOpen = true
                            drawerScroll = 0
                            (this@MainActivity).setCustomisationBlur(customBlurEnabled)
                            motion.begin(ev.y)
                        } else if (drawerOpen && totalY > 0f && drawerScroll == 0 && downScroll == 0) {
                            hideKeyboard()
                            motion.begin(ev.y)
                        }
                    }
                    if (motion.dragging) {
                        motion.drag(ev.y)
                        return true
                    }
                    if (dragTile != null || drawerDragApp != null) {
                            dragX = ev.x
                            dragY = ev.y
                            updateEdge(ev.x, ev.y)
                                                        hoverCell = if (dock.contains(ev.x, ev.y))
                                null else hitCell(ev.x, ev.y, g)
                            invalidate()
                            return true
                        }
                    if (drawerOpen) {
drawerScroll = (drawerScroll - dy.toInt()).coerceIn(0, maxDrawerScroll(drawerList().size)); invalidate(); return true
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    longPressTask?.let { handler.removeCallbacks(it) }
                    longPressTask = null
                    cancelDrag()
                    drawerLongPressConsumed = false
                    resizeId = null
                    if (motion.dragging) motion.release(0f)
                    velocity?.recycle()
                    velocity = null
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (homeLongPressConsumed) {
                        homeLongPressConsumed = false
                        velocity?.recycle()
                        velocity = null
                        return true
                    }

                    longPressTask?.let { handler.removeCallbacks(it) }
                    if (resizeId != null) {
                        resizeId = null
                        resizeSnapshot = emptyList()
                        velocity?.recycle(); velocity = null
                        invalidate()
                        return true
                    }
                    if (motion.dragging) {
                        velocity?.computeCurrentVelocity(1000)
                        motion.release(velocity?.yVelocity ?: 0f)
                        velocity?.recycle(); velocity = null
                        return true
                    }
                    if (dragTile != null || drawerDragApp != null) {
                        dragX = ev.x
                        dragY = ev.y
                        if (!moved) {
                            val held = dragTile
                            cancelDrag()
                            if (held != null && held.page >= 0 && (held.folder.size > 1 || isPhoto(held))) editId = held.id
                            invalidate()
                            return true
                        }
                        val action = dropActionAt(ev.x, ev.y)
                        if (action >= 0) {
                            applyDropAction(action)
                        } else {
                            if (drawerOpen) closeDrawer()
                            commitDrag()
                        }
                        invalidate()
                        return true
                    }
                    if (drawerOpen) {
                        if (drawerLongPressConsumed) {
                            drawerLongPressConsumed = false
                            velocity?.recycle()
                            velocity = null
                            return true
                        }
                        val recentPkgs = prefs.getString("recent_apps", "").orEmpty()
                            .split("|").filter { it.isNotBlank() && it !in hiddenApps() }.take(4)
                        val recentApps = recentPkgs.mapNotNull { appMap[it] }
                        if (!moved && drawerQuery.isBlank() &&
                            ev.y >= drawerTop() + 30f * d &&
                            ev.y <= drawerTop() + 105f * d) {
                            val col = ((ev.x - sidePad()) /
                                ((width - sidePad() * 2f) / 4f)).toInt().coerceIn(0, 3)
                            recentApps.getOrNull(col)?.let { launchPkg(it.pkg) }
                            invalidate()
                            return true
                        }
                        val list = drawerList()
                        val maxS = maxDrawerScroll(list.size)
                        if (!moved) {
                            if (ev.y < drawerTop()) {
                            openInlineSearch()
                        } else if (ev.y >= drawerGridTop()) {
                                val col = ((ev.x - sidePad()) / drawerCellW()).toInt().coerceIn(0, cols - 1)
                                val row = ((ev.y - drawerGridTop() + drawerScroll) / drawerCellH()).toInt()
                                list.getOrNull(row * cols + col)?.let { app -> launchPkg(app.pkg) }
                            }
                        }
                        else { velocity?.computeCurrentVelocity(1000); scroller.fling(0, drawerScroll, 0, -(velocity?.yVelocity?.toInt() ?: 0), 0, 0, 0, maxS); postInvalidateOnAnimation() }
                        velocity?.recycle(); velocity = null; return true
                    }
                    if (!moved) {
                        performClick()
                        if (widget.enabled && currentPage == 0 && widget.handleHomeTap(ev.x, ev.y)) invalidate()
                        else if (pill.contains(ev.x, ev.y)) runCatching { startActivity(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, "").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        else if (dock.contains(ev.x, ev.y)) {
                            val col = ((ev.x - dock.left) / (dock.width() / cols)).toInt().coerceIn(0, cols - 1)
                            tiles.firstOrNull { it.page == -1 && it.col == col }?.let { tapTile(it, dockSlot(dock, col), false, ev.x, ev.y) }
                        } else hitTile(ev.x, ev.y)?.let { tapTile(it, tileBounds(g, it), showLabels, ev.x, ev.y) }
                    } else {
                        val dx = ev.x - downX; val dy = ev.y - downY
                        if (abs(dx) > 75f * d && abs(dx) > abs(dy)) {
                            currentPage = (currentPage + if (dx < 0f) 1 else -1)
                                .coerceIn(0, pages - 1)
                            prefs.edit().putInt("current_page", currentPage).apply()
                            invalidate()
                        }
                    }
                    velocity?.recycle(); velocity = null
                }
            }
            return true
        }
    }
}
