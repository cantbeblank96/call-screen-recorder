package com.callrecorder.screen.ui

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.callrecorder.screen.R
import com.callrecorder.screen.sponsor.CloudFeedbackItem
import com.callrecorder.screen.sponsor.FeedbackDraft
import com.callrecorder.screen.sponsor.FeedbackQuotaState
import com.callrecorder.screen.sponsor.FeedbackStore
import com.callrecorder.screen.sponsor.FeedbackSubmitOutcome
import com.callrecorder.screen.sponsor.SponsorManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-featured User Feedback & Suggestions center:
 * - Enforces text length (10..500), image count (0..3 compressed JPEGs), weekly quota (3/week),
 *   and unresolved-backlog protection (both global server backlog and per-user unresolved count).
 * - Supports one-tap saving to Local Drafts (with images) when blocked or offline, and one-tap
 *   resubmission to the cloud once prior issues are resolved.
 */
class FeedbackActivity : AppCompatActivity() {

    companion object {
        fun createIntent(context: Context): Intent = Intent(context, FeedbackActivity::class.java)
    }

    private var quotaState = FeedbackQuotaState()
    private var selectedCategory: String = "SUGGESTION"
    private var editingDraftId: String? = null
    private val attachedImagePaths = mutableListOf<String>()
    private var isSubmitting = false

    // UI references
    private lateinit var cardSponsorPriority: MaterialCardView
    private lateinit var tvSponsorPriorityBody: TextView
    private lateinit var tvQuotaSummary: TextView
    private lateinit var cardBlockWarning: MaterialCardView
    private lateinit var tvBlockWarningBody: TextView
    private lateinit var tvEditingBanner: TextView
    private lateinit var categoryChipsContainer: LinearLayout
    private lateinit var etContent: EditText
    private lateinit var tvCharCounter: TextView
    private lateinit var tvImageCounter: TextView
    private lateinit var btnAddImages: MaterialButton
    private lateinit var imagePreviewRow: LinearLayout
    private lateinit var etContact: EditText
    private lateinit var btnSaveDraft: MaterialButton
    private lateinit var btnSubmitCloud: MaterialButton
    private lateinit var tvDraftsHeader: TextView
    private lateinit var draftsContainer: LinearLayout
    private lateinit var tvHistoryHeader: TextView
    private lateinit var historyContainer: LinearLayout

    private val pickImagesLauncher = registerForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@registerForActivityResult
        val maxImgs = quotaState.maxImages.coerceAtLeast(1)
        val remaining = maxImgs - attachedImagePaths.size
        if (remaining <= 0) {
            Toast.makeText(this, "最多只能上传 $maxImgs 张图片", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        val toProcess = uris.take(remaining)
        if (uris.size > remaining) {
            Toast.makeText(this, "最多支持 $maxImgs 张图片，已自动截取前 $remaining 张", Toast.LENGTH_SHORT).show()
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val added = mutableListOf<String>()
            toProcess.forEach { uri ->
                val f = FeedbackStore.compressImageUriToStagingFile(applicationContext, uri)
                if (f != null && f.isFile) added.add(f.absolutePath)
            }
            withContext(Dispatchers.Main) {
                attachedImagePaths.addAll(added)
                renderImagePreviews()
                if (added.isEmpty()) {
                    Toast.makeText(this@FeedbackActivity, "图片读取失败，请换一张尝试", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildRootView())
        renderCategoryChips()
        renderImagePreviews()
        renderLocalDrafts()
        refreshQuotaFromServer(showToast = false)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            FeedbackStore.cleanupStagingDir(applicationContext)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun col(resId: Int): Int = ContextCompat.getColor(this, resId)

    private fun buildRootView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(col(R.color.csr_page_bg))
        }

        // Top Bar (Android 15 Edge-to-Edge safe via SystemBarInsets)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF0F172A.toInt())
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        SystemBarInsets.apply(topBar)
        val btnBack = TextView(this).apply {
            text = "← 返回"
            contentDescription = "返回"
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(6), dp(12), dp(6))
            setOnClickListener { finish() }
        }
        val tvTitle = TextView(this).apply {
            text = "💬 反馈与建议"
            textSize = 16.5f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            gravity = Gravity.CENTER
        }
        val btnRefresh = TextView(this).apply {
            text = "🔄 刷新"
            contentDescription = "刷新配额与反馈进度"
            textSize = 13.5f
            setTextColor(0xFF93C5FD.toInt())
            setPadding(dp(10), dp(6), dp(8), dp(6))
            setOnClickListener { refreshQuotaFromServer(showToast = true) }
        }
        topBar.addView(btnBack)
        topBar.addView(tvTitle)
        topBar.addView(btnRefresh)
        root.addView(topBar)

        // Scrollable Body
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        SystemBarInsets.apply(null, scroll, includeImeOnBottom = true)
        val contentCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(28))
        }

        // 0. Sponsor Priority VIP Banner (shown when user is a sponsor)
        cardSponsorPriority = createCard().apply {
            setCardBackgroundColor(col(R.color.csr_vip_bg))
            strokeColor = 0xFFF59E0B.toInt()
            strokeWidth = dp(1)
            visibility = View.GONE
        }
        val vipCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(11), dp(14), dp(11))
        }
        vipCol.addView(TextView(this).apply {
            text = "⭐ 赞助者专属优先处理通道"
            textSize = 13.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(col(R.color.csr_warn_title))
        })
        tvSponsorPriorityBody = TextView(this).apply {
            textSize = 12f
            setTextColor(col(R.color.csr_warn_body))
            setPadding(0, dp(3), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        vipCol.addView(tvSponsorPriorityBody)
        cardSponsorPriority.addView(vipCol)
        contentCol.addView(cardSponsorPriority)

        // 1. Quota & Server Status Card
        val statusCard = createCard().apply {
            setCardBackgroundColor(col(R.color.csr_card_bg))
        }
        val statusCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        statusCol.addView(TextView(this).apply {
            text = "📊 云端反馈状态与提交规则"
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(col(R.color.csr_text_primary))
        })
        tvQuotaSummary = TextView(this).apply {
            text = "正在获取云端配额与积压状态..."
            textSize = 12.5f
            setTextColor(col(R.color.csr_text_secondary))
            setPadding(0, dp(6), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        statusCol.addView(tvQuotaSummary)
        statusCard.addView(statusCol)
        contentCol.addView(statusCard, marginTopParams(8))

        // 2. Backlog / Quota Warning Banner (shown when blocked)
        cardBlockWarning = createCard().apply {
            setCardBackgroundColor(col(R.color.csr_warn_bg))
            strokeColor = 0xFFF59E0B.toInt()
            strokeWidth = dp(1)
            visibility = View.GONE
        }
        val warnCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        warnCol.addView(TextView(this).apply {
            text = "⏳ 暂缓提交至云端 · 推荐先存为本地草稿"
            textSize = 13.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(col(R.color.csr_warn_title))
        })
        tvBlockWarningBody = TextView(this).apply {
            textSize = 12.5f
            setTextColor(col(R.color.csr_warn_body))
            setPadding(0, dp(4), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        warnCol.addView(tvBlockWarningBody)
        cardBlockWarning.addView(warnCol)
        contentCol.addView(cardBlockWarning, marginTopParams(10))

        // 3. Feedback Composer Card
        val formCard = createCard().apply { setCardBackgroundColor(col(R.color.csr_card_bg)) }
        val formCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        formCol.addView(TextView(this).apply {
            text = "✍️ 撰写反馈与建议"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(col(R.color.csr_text_primary))
        })

        tvEditingBanner = TextView(this).apply {
            text = ""
            textSize = 12f
            setTextColor(col(R.color.csr_info_text))
            setBackgroundColor(col(R.color.csr_info_bg))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = View.GONE
        }
        formCol.addView(tvEditingBanner, marginTopParams(8))

        // Category pills row
        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        categoryChipsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        chipScroll.addView(categoryChipsContainer)
        formCol.addView(chipScroll, marginTopParams(10))

        // Content EditText
        etContent = EditText(this).apply {
            hint = "请清晰描述您遇到的问题、机型/复现步骤，或希望新增的功能建议（10 ~ 500 字）..."
            textSize = 13.5f
            setTextColor(col(R.color.csr_text_primary))
            setHintTextColor(col(R.color.csr_hint_text))
            gravity = Gravity.TOP or Gravity.START
            minLines = 5
            maxLines = 9
            setPadding(dp(12), dp(10), dp(12), dp(10))
            filters = arrayOf(InputFilter.LengthFilter(FeedbackStore.DEFAULT_MAX_TEXT_LEN))
            background = GradientDrawable().apply {
                setColor(col(R.color.csr_input_bg))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), col(R.color.csr_stroke_subtle))
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    updateCharCounter()
                }
            })
        }
        formCol.addView(etContent, marginTopParams(10))

        tvCharCounter = TextView(this).apply {
            text = "0 / 500 字（至少 10 字）"
            textSize = 11.5f
            gravity = Gravity.END
            setTextColor(col(R.color.csr_text_muted))
        }
        formCol.addView(tvCharCounter, marginTopParams(4))

        // Image Attachment Row
        val imgHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tvImageCounter = TextView(this).apply {
            text = "🖼️ 附带截图（0 / 3 张，选填）"
            textSize = 13f
            setTextColor(col(R.color.csr_text_secondary))
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnAddImages = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "+ 选择图片"
            textSize = 12f
            insetTop = 0
            insetBottom = 0
            minimumHeight = dp(34)
            minHeight = dp(34)
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener {
                val maxImgs = quotaState.maxImages.coerceAtLeast(1)
                if (attachedImagePaths.size >= maxImgs) {
                    Toast.makeText(this@FeedbackActivity, "最多只能上传 $maxImgs 张图片", Toast.LENGTH_SHORT).show()
                } else {
                    pickImagesLauncher.launch("image/*")
                }
            }
        }
        imgHeaderRow.addView(tvImageCounter)
        imgHeaderRow.addView(btnAddImages)
        formCol.addView(imgHeaderRow, marginTopParams(12))

        imagePreviewRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        formCol.addView(imagePreviewRow, marginTopParams(8))

        // Optional Contact Input
        etContact = EditText(this).apply {
            hint = "选填：联系方式（邮箱 / GitHub / 微信号，仅用于回复定位，最多 80 字）"
            textSize = 12.5f
            setTextColor(col(R.color.csr_text_primary))
            setHintTextColor(col(R.color.csr_hint_text))
            isSingleLine = true
            setPadding(dp(12), dp(9), dp(12), dp(9))
            filters = arrayOf(InputFilter.LengthFilter(80))
            background = GradientDrawable().apply {
                setColor(col(R.color.csr_input_bg))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), col(R.color.csr_stroke_subtle))
            }
        }
        formCol.addView(etContact, marginTopParams(10))

        // Submit & Local Draft Action Buttons
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        btnSaveDraft = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "💾 存为草稿"
            textSize = 12f
            maxLines = 1
            isSingleLine = true
            insetTop = 0
            insetBottom = 0
            setPadding(dp(8), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(8) }
            setOnClickListener { saveCurrentFormAsDraft(blockReason = if (!quotaState.canSubmitNow) quotaState.blockReason else "") }
        }
        btnSubmitCloud = MaterialButton(this).apply {
            text = "📤 提交到云端"
            textSize = 12.5f
            maxLines = 1
            isSingleLine = true
            insetTop = 0
            insetBottom = 0
            setPadding(dp(8), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1.25f)
            setOnClickListener { handleCloudSubmitFromForm() }
        }
        btnRow.addView(btnSaveDraft)
        btnRow.addView(btnSubmitCloud)
        formCol.addView(btnRow, marginTopParams(14))

        formCard.addView(formCol)
        contentCol.addView(formCard, marginTopParams(12))

        // 4. Local Drafts Section
        tvDraftsHeader = TextView(this).apply {
            text = "📦 本地暂存草稿（0）"
            textSize = 14.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(col(R.color.csr_text_primary))
        }
        contentCol.addView(tvDraftsHeader, marginTopParams(16))

        draftsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        contentCol.addView(draftsContainer, marginTopParams(8))

        // 5. Cloud Feedback History Section
        tvHistoryHeader = TextView(this).apply {
            text = "☁️ 我的云端反馈记录（0）"
            textSize = 14.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(col(R.color.csr_text_primary))
        }
        contentCol.addView(tvHistoryHeader, marginTopParams(16))

        historyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        contentCol.addView(historyContainer, marginTopParams(8))

        scroll.addView(contentCol)
        root.addView(scroll)
        return root
    }

    private fun createCard(): MaterialCardView = MaterialCardView(this).apply {
        radius = dp(14).toFloat()
        cardElevation = dp(2).toFloat()
        useCompatPadding = false
    }

    private fun marginTopParams(topDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(topDp) }

    private fun renderCategoryChips() {
        categoryChipsContainer.removeAllViews()
        val categories = listOf(
            "BUG" to "🐛 Bug 反馈",
            "SUGGESTION" to "💡 功能建议",
            "UX" to "🎨 体验优化",
            "OTHER" to "❓ 其他"
        )
        categories.forEach { (code, label) ->
            val selected = code == selectedCategory
            val chip = TextView(this).apply {
                text = label
                textSize = 12.5f
                setTextColor(if (selected) Color.WHITE else col(R.color.csr_text_secondary))
                setPadding(dp(12), dp(7), dp(12), dp(7))
                background = GradientDrawable().apply {
                    setColor(if (selected) 0xFF0EA5E9.toInt() else col(R.color.csr_chip_bg))
                    cornerRadius = dp(18).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    selectedCategory = code
                    renderCategoryChips()
                }
            }
            categoryChipsContainer.addView(chip)
        }
    }

    private fun updateCharCounter() {
        val len = etContent.text?.toString()?.trim()?.length ?: 0
        val minL = quotaState.minTextLength
        val maxL = quotaState.maxTextLength
        tvCharCounter.text = when {
            len == 0 -> "0 / $maxL 字（至少 $minL 字）"
            len < minL -> "$len / $maxL 字（还差 ${minL - len} 字）"
            else -> "$len / $maxL 字 ✓"
        }
        tvCharCounter.setTextColor(
            when {
                len in minL..maxL -> 0xFF059669.toInt()
                len > maxL -> 0xFFDC2626.toInt()
                else -> 0xFF64748B.toInt()
            }
        )
    }

    private fun renderImagePreviews() {
        val maxImgs = quotaState.maxImages.coerceAtLeast(1)
        tvImageCounter.text = "🖼️ 附带截图（${attachedImagePaths.size} / $maxImgs 张，选填）"
        btnAddImages.isEnabled = attachedImagePaths.size < maxImgs
        imagePreviewRow.removeAllViews()
        if (attachedImagePaths.isEmpty()) {
            imagePreviewRow.visibility = View.GONE
            return
        }
        imagePreviewRow.visibility = View.VISIBLE
        attachedImagePaths.forEachIndexed { idx, path ->
            val frame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(76), dp(76)).apply {
                    marginEnd = dp(10)
                }
            }
            val iv = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(0xFFE2E8F0.toInt())
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                val bmp = runCatching { BitmapFactory.decodeFile(path, opts) }.getOrNull()
                if (bmp != null) setImageBitmap(bmp)
                setOnClickListener { showImagePreviewDialog(path) }
            }
            val btnRemove = TextView(this).apply {
                text = "×"
                textSize = 13f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xCCDC2626.toInt())
                }
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(2)
                    marginEnd = dp(2)
                }
                setOnClickListener {
                    attachedImagePaths.removeAt(idx)
                    renderImagePreviews()
                }
            }
            frame.addView(iv)
            frame.addView(btnRemove)
            imagePreviewRow.addView(frame)
        }
    }

    private fun showImagePreviewDialog(path: String) {
        val bmp = runCatching { BitmapFactory.decodeFile(path) }.getOrNull() ?: return
        val iv = ImageView(this).apply {
            setImageBitmap(bmp)
            adjustViewBounds = true
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("已选截图预览")
            .setView(iv)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun refreshQuotaFromServer(showToast: Boolean) {
        lifecycleScope.launch(Dispatchers.IO) {
            val state = FeedbackStore.fetchQuotaAndHistory(applicationContext)
            withContext(Dispatchers.Main) {
                quotaState = state
                etContent.filters = arrayOf(InputFilter.LengthFilter(state.maxTextLength))
                updateCharCounter()
                renderQuotaUi()
                renderImagePreviews()
                renderCloudHistory()
                if (showToast) {
                    Toast.makeText(
                        this@FeedbackActivity,
                        if (state.offline) "暂时无法连接云端，可继续使用本地草稿" else "已刷新最新配额与处理进度",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun renderQuotaUi() {
        val q = quotaState
        val localSupporter = SponsorManager.getSupporterStatus(applicationContext)
        val effectiveSponsor = q.isSponsor || localSupporter.totalAmountFen > 0L
        val effectiveFen = maxOf(q.sponsorAmountFen, localSupporter.totalAmountFen)
        if (effectiveSponsor) {
            cardSponsorPriority.visibility = View.VISIBLE
            tvSponsorPriorityBody.text =
                "感谢您的支持（累计赞助 ${SponsorManager.formatYuan(effectiveFen)}）！您提交的所有反馈将在服务端自动置顶，享有优先排查与修复排期。"
        } else {
            cardSponsorPriority.visibility = View.GONE
        }

        if (q.offline) {
            tvQuotaSummary.text = "当前离线或云端暂不可达 · 字数限制 ${q.minTextLength}~${q.maxTextLength} 字 · 最多 ${q.maxImages} 张图片\n⭐ 赞助支持过的用户提交的反馈将优先处理；您可先保存至本地草稿，联网后一键提交。"
        } else {
            val statusWord = if (q.canSubmitNow) "✅ 云端通道畅通，可直接提交" else "⏳ 当前暂缓提交（建议先存本地草稿）"
            tvQuotaSummary.text = buildString {
                append("$statusWord\n")
                append("本周配额：${q.weeklyUsed} / ${q.weeklyLimit} 次  ·  ")
                append("我的未解决：${q.userOpenCount} / ${q.userOpenLimit} 条\n")
                append("全服待处理：${q.globalOpenCount} / ${q.globalOpenLimit} 条  ·  ")
                append("字数 ${q.minTextLength}~${q.maxTextLength} 字 · 图片 ≤${q.maxImages} 张")
                if (!effectiveSponsor) {
                    append("\n⭐ 优先机制：赞助支持过的用户提交的反馈将优先排期处理，普通用户反馈也会认真跟进。")
                }
            }
        }

        if (!q.canSubmitNow && q.blockMessage.isNotBlank()) {
            cardBlockWarning.visibility = View.VISIBLE
            tvBlockWarningBody.text = q.blockMessage
            btnSubmitCloud.text = if (q.offline) "📤 尝试连接提交" else "⏳ 检查并提交"
        } else {
            cardBlockWarning.visibility = View.GONE
            btnSubmitCloud.text = "📤 提交到云端"
        }
    }

    private fun saveCurrentFormAsDraft(blockReason: String = "") {
        val text = etContent.text?.toString()?.trim().orEmpty()
        if (text.isEmpty() && attachedImagePaths.isEmpty()) {
            Toast.makeText(this, "请先填写一些反馈内容再保存草稿", Toast.LENGTH_SHORT).show()
            return
        }
        val contact = etContact.text?.toString()?.trim().orEmpty()
        FeedbackStore.saveDraft(
            context = applicationContext,
            existingDraftId = editingDraftId,
            category = selectedCategory,
            content = text,
            contact = contact,
            sourceImagePaths = attachedImagePaths.toList(),
            lastBlockReason = blockReason
        )
        clearForm()
        renderLocalDrafts()
        Toast.makeText(this, "✅ 已暂存到本地草稿箱，待之前的问题解决后可一键提交", Toast.LENGTH_LONG).show()
    }

    private fun clearForm() {
        editingDraftId = null
        tvEditingBanner.visibility = View.GONE
        etContent.setText("")
        etContact.setText("")
        attachedImagePaths.clear()
        renderImagePreviews()
        updateCharCounter()
    }

    private fun handleCloudSubmitFromForm() {
        if (isSubmitting) return
        val content = etContent.text?.toString()?.trim().orEmpty()
        val contact = etContact.text?.toString()?.trim().orEmpty()
        val minL = quotaState.minTextLength
        val maxL = quotaState.maxTextLength

        if (content.length < minL) {
            Toast.makeText(this, "反馈内容过短，请至少填写 $minL 个字", Toast.LENGTH_SHORT).show()
            return
        }
        if (content.length > maxL) {
            Toast.makeText(this, "反馈内容不能超过 $maxL 字", Toast.LENGTH_SHORT).show()
            return
        }
        if (attachedImagePaths.size > quotaState.maxImages) {
            Toast.makeText(this, "最多只能上传 ${quotaState.maxImages} 张图片", Toast.LENGTH_SHORT).show()
            return
        }

        // If we already know the server has backlog or user has unresolved feedbacks, proactively prompt local save
        if (!quotaState.canSubmitNow && !quotaState.offline) {
            showBacklogPromptDialog(
                reason = quotaState.blockReason,
                message = quotaState.blockMessage,
                allowRetryServer = true,
                onSaveLocal = { saveCurrentFormAsDraft(quotaState.blockReason) },
                onRetryServer = {
                    promptSystemInfoAndSubmit(
                        category = selectedCategory,
                        content = content,
                        contact = contact,
                        imagePaths = attachedImagePaths.toList(),
                        draftIdToDeleteOnSuccess = editingDraftId,
                        fromDraftCard = false
                    )
                }
            )
            return
        }

        promptSystemInfoAndSubmit(
            category = selectedCategory,
            content = content,
            contact = contact,
            imagePaths = attachedImagePaths.toList(),
            draftIdToDeleteOnSuccess = editingDraftId,
            fromDraftCard = false
        )
    }

    /**
     * Transparently lays out every single technical system-info field before submitting,
     * explaining why it helps developers reproduce & test on the exact ROM/Android version,
     * and letting the user explicitly opt in or opt out.
     */
    private fun promptSystemInfoAndSubmit(
        category: String,
        content: String,
        contact: String,
        imagePaths: List<String>,
        draftIdToDeleteOnSuccess: String?,
        fromDraftCard: Boolean
    ) {
        val sysInfo = FeedbackStore.collectTransparentSystemInfo(applicationContext)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        container.addView(TextView(this).apply {
            text = "为了方便开发者在相同机型与系统版本上精准复现和测试您遇到的问题，您可以选择是否将以下本机系统环境信息随本次反馈一并上传（绝不包含手机号、IMEI、通讯录或任何个人隐私数据）："
            textSize = 12.5f
            setTextColor(0xFF334155.toInt())
            setLineSpacing(dp(2).toFloat(), 1f)
        })

        val scrollBox = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(250)
            ).apply { topMargin = dp(10) }
            background = GradientDrawable().apply {
                setColor(0xFFF8FAFC.toInt())
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), 0xFFCBD5E1.toInt())
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val infoListCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sysInfo.forEach { (k, v) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(4), 0, dp(4))
            }
            row.addView(TextView(this).apply {
                text = "• $k："
                textSize = 12f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(0xFF0F172A.toInt())
            })
            row.addView(TextView(this).apply {
                text = v
                textSize = 12f
                setTextColor(0xFF475569.toInt())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            infoListCol.addView(row)
        }
        scrollBox.addView(infoListCol)
        container.addView(scrollBox)

        MaterialAlertDialogBuilder(this)
            .setTitle("📱 是否一并附带本机系统信息？")
            .setView(container)
            .setPositiveButton("✅ 附带以上信息并提交") { _, _ ->
                executeCloudSubmit(
                    category = category,
                    content = content,
                    contact = contact,
                    imagePaths = imagePaths,
                    draftIdToDeleteOnSuccess = draftIdToDeleteOnSuccess,
                    fromDraftCard = fromDraftCard,
                    includeSystemInfo = true,
                    systemInfoMap = sysInfo
                )
            }
            .setNeutralButton("🔒 不附带，仅提交反馈") { _, _ ->
                executeCloudSubmit(
                    category = category,
                    content = content,
                    contact = contact,
                    imagePaths = imagePaths,
                    draftIdToDeleteOnSuccess = draftIdToDeleteOnSuccess,
                    fromDraftCard = fromDraftCard,
                    includeSystemInfo = false,
                    systemInfoMap = null
                )
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun executeCloudSubmit(
        category: String,
        content: String,
        contact: String,
        imagePaths: List<String>,
        draftIdToDeleteOnSuccess: String?,
        fromDraftCard: Boolean = false,
        includeSystemInfo: Boolean = false,
        systemInfoMap: Map<String, String>? = null
    ) {
        if (isSubmitting) return
        isSubmitting = true
        btnSubmitCloud.isEnabled = false
        btnSubmitCloud.text = "正在提交..."

        lifecycleScope.launch(Dispatchers.IO) {
            val outcome = FeedbackStore.submitFeedback(
                context = applicationContext,
                category = category,
                content = content,
                contact = contact,
                imagePaths = imagePaths,
                includeSystemInfo = includeSystemInfo,
                systemInfoMap = systemInfoMap
            )
            withContext(Dispatchers.Main) {
                isSubmitting = false
                btnSubmitCloud.isEnabled = true
                when (outcome) {
                    is FeedbackSubmitOutcome.Success -> {
                        if (!draftIdToDeleteOnSuccess.isNullOrBlank()) {
                            FeedbackStore.deleteDraft(applicationContext, draftIdToDeleteOnSuccess)
                        }
                        if (!fromDraftCard) {
                            clearForm()
                        }
                        outcome.quota?.let { quotaState = it }
                        renderQuotaUi()
                        renderLocalDrafts()
                        renderCloudHistory()
                        val priNote = if (outcome.isSponsor) "（已进入⭐赞助者优先队列）" else ""
                        Toast.makeText(
                            this@FeedbackActivity,
                            "🎉 反馈 #${outcome.feedbackId} 已提交至云端$priNote！",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    is FeedbackSubmitOutcome.BlockedRecommendLocal -> {
                        renderQuotaUi()
                        if (fromDraftCard) {
                            MaterialAlertDialogBuilder(this@FeedbackActivity)
                                .setTitle("暂时还不能提交至云端")
                                .setMessage("${outcome.message}\n\n您的本地草稿已安全保留，待之前的问题解决后再点击「立即提交」即可。")
                                .setPositiveButton("我知道了", null)
                                .show()
                        } else {
                            showBacklogPromptDialog(
                                reason = outcome.reason,
                                message = outcome.message,
                                allowRetryServer = false,
                                onSaveLocal = { saveCurrentFormAsDraft(outcome.reason) },
                                onRetryServer = null
                            )
                        }
                        refreshQuotaFromServer(showToast = false)
                    }
                    is FeedbackSubmitOutcome.ValidationError -> {
                        renderQuotaUi()
                        Toast.makeText(this@FeedbackActivity, outcome.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun showBacklogPromptDialog(
        reason: String,
        message: String,
        allowRetryServer: Boolean,
        onSaveLocal: () -> Unit,
        onRetryServer: (() -> Unit)?
    ) {
        val title = when (reason) {
            "server_backlog_full" -> "云端待处理反馈较多"
            "user_unresolved_limit" -> "您有未解决的反馈待处理"
            "weekly_quota_exceeded" -> "本周反馈次数已达上限"
            else -> "建议先暂存到本地草稿"
        }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("💾 暂存到本地草稿") { _, _ -> onSaveLocal() }
            .setNegativeButton("继续编辑", null)
        if (allowRetryServer && onRetryServer != null) {
            builder.setNeutralButton("刷新并重试提交") { _, _ -> onRetryServer() }
        }
        builder.show()
    }

    private fun renderLocalDrafts() {
        val drafts = FeedbackStore.getDrafts(applicationContext)
        tvDraftsHeader.text = "📦 本地暂存草稿（${drafts.size}）"
        draftsContainer.removeAllViews()
        if (drafts.isEmpty()) {
            draftsContainer.addView(TextView(this).apply {
                text = "暂无本地草稿。当服务器积压较多、您还有未解决反馈或当前离线时，可随时将内容与图片暂存在此处。"
                textSize = 12f
                setTextColor(0xFF64748B.toInt())
                setPadding(dp(4), dp(2), dp(4), dp(4))
            })
            return
        }
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)
        drafts.forEach { d ->
            val card = createCard().apply {
                setCardBackgroundColor(Color.WHITE)
                strokeColor = 0xFFE2E8F0.toInt()
                strokeWidth = dp(1)
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(11), dp(12), dp(11))
            }
            val metaRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            metaRow.addView(TextView(this).apply {
                text = "${FeedbackStore.categoryLabel(d.category)} · ${fmt.format(Date(d.savedAtSec * 1000L))}"
                textSize = 12f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(0xFF334155.toInt())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (d.localImagePaths.isNotEmpty()) {
                metaRow.addView(TextView(this).apply {
                    text = "🖼️ ${d.localImagePaths.size} 张图"
                    textSize = 11.5f
                    setTextColor(0xFF0284C7.toInt())
                })
            }
            col.addView(metaRow)

            col.addView(TextView(this).apply {
                text = d.content.ifBlank { "（仅含图片）" }
                textSize = 13f
                setTextColor(0xFF0F172A.toInt())
                maxLines = 4
                setPadding(0, dp(6), 0, dp(8))
            })

            val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val btnSendNow = MaterialButton(this).apply {
                text = "📤 立即提交"
                textSize = 11.5f
                maxLines = 1
                isSingleLine = true
                insetTop = 0
                insetBottom = 0
                setPadding(dp(6), 0, dp(6), 0)
                minimumHeight = dp(34)
                minHeight = dp(34)
                layoutParams = LinearLayout.LayoutParams(0, dp(34), 1.35f).apply { marginEnd = dp(6) }
                setOnClickListener {
                    if (d.content.trim().length < quotaState.minTextLength) {
                        Toast.makeText(
                            this@FeedbackActivity,
                            "草稿内容不足 ${quotaState.minTextLength} 字，请先点「编辑」补充后再提交",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@setOnClickListener
                    }
                    promptSystemInfoAndSubmit(
                        category = d.category,
                        content = d.content,
                        contact = d.contact,
                        imagePaths = d.localImagePaths,
                        draftIdToDeleteOnSuccess = d.draftId,
                        fromDraftCard = true
                    )
                }
            }
            val btnEdit = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "✏️ 编辑"
                textSize = 11.5f
                maxLines = 1
                isSingleLine = true
                insetTop = 0
                insetBottom = 0
                setPadding(dp(6), 0, dp(6), 0)
                minimumHeight = dp(34)
                minHeight = dp(34)
                layoutParams = LinearLayout.LayoutParams(0, dp(34), 0.95f).apply { marginEnd = dp(6) }
                setOnClickListener { loadDraftIntoForm(d) }
            }
            val btnDel = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "🗑️ 删除"
                textSize = 11.5f
                maxLines = 1
                isSingleLine = true
                insetTop = 0
                insetBottom = 0
                setPadding(dp(6), 0, dp(6), 0)
                minimumHeight = dp(34)
                minHeight = dp(34)
                layoutParams = LinearLayout.LayoutParams(0, dp(34), 0.95f)
                setOnClickListener {
                    MaterialAlertDialogBuilder(this@FeedbackActivity)
                        .setTitle("删除这条本地草稿？")
                        .setMessage("删除后草稿文字与本地暂存图片将一并清理。")
                        .setPositiveButton("删除") { _, _ ->
                            if (editingDraftId == d.draftId) clearForm()
                            FeedbackStore.deleteDraft(applicationContext, d.draftId)
                            renderLocalDrafts()
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
            actionRow.addView(btnSendNow)
            actionRow.addView(btnEdit)
            actionRow.addView(btnDel)
            col.addView(actionRow)
            card.addView(col)
            draftsContainer.addView(card, marginTopParams(8))
        }
    }

    private fun loadDraftIntoForm(d: FeedbackDraft) {
        editingDraftId = d.draftId
        selectedCategory = d.category
        renderCategoryChips()
        etContent.setText(d.content)
        etContent.setSelection(etContent.text?.length ?: 0)
        etContact.setText(d.contact)
        attachedImagePaths.clear()
        attachedImagePaths.addAll(d.localImagePaths.filter { File(it).isFile })
        renderImagePreviews()
        updateCharCounter()
        tvEditingBanner.text = "✏️ 正在编辑本地草稿（提交成功后将自动从草稿箱清除）"
        tvEditingBanner.visibility = View.VISIBLE
        Toast.makeText(this, "已载入草稿到上方编辑框", Toast.LENGTH_SHORT).show()
    }

    private fun renderCloudHistory() {
        val list = quotaState.myFeedbacks
        tvHistoryHeader.text = "☁️ 我的云端反馈记录（${list.size}）"
        historyContainer.removeAllViews()
        if (list.isEmpty()) {
            historyContainer.addView(TextView(this).apply {
                text = if (quotaState.offline) "离线模式下暂未加载云端历史记录。" else "您还没有向云端提交过反馈。欢迎随时提出宝贵建议！"
                textSize = 12f
                setTextColor(0xFF64748B.toInt())
                setPadding(dp(4), dp(2), dp(4), dp(4))
            })
            return
        }
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        list.forEach { f ->
            historyContainer.addView(buildCloudFeedbackCard(f, fmt), marginTopParams(8))
        }
    }

    private fun buildCloudFeedbackCard(f: CloudFeedbackItem, fmt: SimpleDateFormat): View {
        val resolved = f.status.equals("RESOLVED", ignoreCase = true)
        val card = createCard().apply {
            setCardBackgroundColor(col(R.color.csr_card_bg))
            strokeColor = if (resolved) 0xFF10B981.toInt() else 0xFFF59E0B.toInt()
            strokeWidth = dp(1)
        }
        val colLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(11), dp(12), dp(11))
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(this).apply {
            val vipPrefix = if (f.isSponsor) "⭐优先 · " else ""
            text = "$vipPrefix#${f.id} · ${FeedbackStore.categoryLabel(f.category)}"
            textSize = 12.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(if (f.isSponsor) col(R.color.csr_warn_title) else col(R.color.csr_text_primary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        topRow.addView(TextView(this).apply {
            text = if (resolved) "✅ 已解决" else "⏳ 待处理"
            textSize = 11.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(if (resolved) col(R.color.csr_badge_resolved_text) else col(R.color.csr_badge_open_text))
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = GradientDrawable().apply {
                setColor(if (resolved) col(R.color.csr_badge_resolved_bg) else col(R.color.csr_badge_open_bg))
                cornerRadius = dp(10).toFloat()
            }
        })
        colLayout.addView(topRow)

        colLayout.addView(TextView(this).apply {
            val imgSuffix = if (f.imageCount > 0) " · 🖼️ 附 ${f.imageCount} 张图" else ""
            val sysSuffix = if (f.hasSystemInfo) " · 📱 附系统信息" else " · 🔒 未附系统信息"
            text = "${fmt.format(Date(f.createdAtSec * 1000L))}$imgSuffix$sysSuffix"
            textSize = 11f
            setTextColor(col(R.color.csr_text_muted))
            setPadding(0, dp(3), 0, dp(6))
        })

        colLayout.addView(TextView(this).apply {
            text = f.content
            textSize = 13f
            setTextColor(col(R.color.csr_text_primary))
            setLineSpacing(dp(2).toFloat(), 1f)
        })

        if (f.adminReply.isNotBlank()) {
            colLayout.addView(TextView(this).apply {
                text = "💬 作者回复：${f.adminReply}"
                textSize = 12.5f
                setTextColor(col(R.color.csr_success_text))
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(col(R.color.csr_success_bg))
                    cornerRadius = dp(8).toFloat()
                }
            }, marginTopParams(8))
        }

        card.addView(colLayout)
        return card
    }
}
