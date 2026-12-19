package com.callrecorder.screen.guide

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.callrecorder.screen.databinding.ActivityDeviceGuideBinding
import com.callrecorder.screen.databinding.ItemGuideStepBinding
import com.callrecorder.screen.shizuku.ShizukuInstaller
import com.callrecorder.screen.shizuku.ShizukuManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import rikka.shizuku.Shizuku

class DeviceGuideActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDeviceGuideBinding
    private var selectedBrandOverride: String? = null

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        runOnUiThread {
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                toast("Shizuku 授权成功！")
            }
            renderGuide()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDeviceGuideBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.callrecorder.screen.ui.SystemBarInsets.apply(binding.root, binding.root)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnSwitchBrand.setOnClickListener { showBrandPickerDialog() }

        Shizuku.addRequestPermissionResultListener(shizukuPermListener)
        renderGuide()
    }

    override fun onResume() {
        super.onResume()
        renderGuide()
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        super.onDestroy()
    }

    private fun renderGuide() {
        val profile = DeviceGuideProvider.buildGuide(this, selectedBrandOverride)
        binding.tvGuideBrandTitle.text = profile.brandDisplayName
        binding.tvGuideSummary.text = profile.recommendedPlanSummary
        binding.tvGuideHighlight.text = profile.highlightTip

        val container = binding.containerGuideSteps
        container.removeAllViews()
        val inflater = LayoutInflater.from(this)

        for (step in profile.steps) {
            val itemBinding = ItemGuideStepBinding.inflate(inflater, container, false)
            itemBinding.tvStepTitle.text = "第 ${step.number} 步 · ${step.title}"
            itemBinding.tvStepDesc.text = step.description

            if (!step.badgeText.isNullOrBlank()) {
                itemBinding.tvStepBadge.visibility = View.VISIBLE
                itemBinding.tvStepBadge.text = if (step.isDone) "✅ ${step.badgeText}" else step.badgeText
                itemBinding.tvStepBadge.setTextColor(
                    if (step.isDone) Color.parseColor("#2E7D32") else Color.parseColor("#E65100")
                )
            } else {
                itemBinding.tvStepBadge.visibility = View.GONE
            }

            if (!step.actionLabel.isNullOrBlank() && step.actionType != GuideActionType.NONE) {
                itemBinding.btnStepAction.visibility = View.VISIBLE
                itemBinding.btnStepAction.text = step.actionLabel
                itemBinding.btnStepAction.setOnClickListener { executeAction(step.actionType) }
            } else {
                itemBinding.btnStepAction.visibility = View.GONE
            }

            container.addView(itemBinding.root)
        }
    }

    private fun executeAction(action: GuideActionType) {
        when (action) {
            GuideActionType.INSTALL_SHIZUKU -> {
                ShizukuInstaller.launchBundledInstaller(this).onSuccess { launched ->
                    if (!launched) {
                        toast("请先允许“安装未知应用”，返回后再点一次即可安装 Shizuku")
                    }
                }.onFailure { err ->
                    toast("拉起安装失败：${err.message}")
                }
            }
            GuideActionType.OPEN_SHIZUKU -> {
                if (!ShizukuInstaller.openShizukuApp(this)) {
                    toast("未安装 Shizuku，请先完成第 1 步安装")
                }
            }
            GuideActionType.AUTH_SHIZUKU -> {
                if (!ShizukuManager.isBinderAlive()) {
                    toast("请先启动 Shizuku 服务，然后再点一键授权")
                } else {
                    ShizukuManager.requestPermission()
                }
            }
            GuideActionType.OPEN_DEV_OPTIONS -> {
                if (!tryStartIntent(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))) {
                    tryStartIntent(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
                    toast("未开启开发者选项，已为你打开「关于手机」，请连点版本号 7 次")
                }
            }
            GuideActionType.OPEN_ABOUT_PHONE -> {
                if (!tryStartIntent(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))) {
                    tryStartIntent(Intent(Settings.ACTION_SETTINGS))
                }
            }
            GuideActionType.OPEN_STARTUP_MANAGER -> {
                val honorStartup = Intent().setComponent(
                    ComponentName("com.hihonor.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                )
                val huaweiStartup = Intent().setComponent(
                    ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                )
                val honorStartupAlt = Intent().setComponent(
                    ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                )
                val opened = tryStartIntent(honorStartupAlt) || tryStartIntent(honorStartup) || tryStartIntent(huaweiStartup)
                if (!opened) {
                    openAppDetails(ShizukuInstaller.SHIZUKU_PACKAGE)
                    toast("已打开应用详情，请进入「应用启动管理」关闭自动管理开关")
                }
            }
            GuideActionType.OPEN_SHIZUKU_APP_INFO -> openAppDetails(ShizukuInstaller.SHIZUKU_PACKAGE)
            GuideActionType.OPEN_SELF_APP_INFO -> openAppDetails(packageName)
            GuideActionType.OPEN_OVERLAY_PERMISSION -> {
                tryStartIntent(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            GuideActionType.OPEN_ALL_FILES_PERMISSION -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val ok = tryStartIntent(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                    )
                    if (!ok) tryStartIntent(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } else {
                    openAppDetails(packageName)
                }
            }
            GuideActionType.NONE -> Unit
        }
    }

    private fun openAppDetails(pkg: String) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
        if (!tryStartIntent(intent)) {
            tryStartIntent(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun tryStartIntent(intent: Intent): Boolean {
        return try {
            startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun showBrandPickerDialog() {
        val labels = DeviceGuideProvider.ALL_BRAND_KEYS.map { it.second }.toTypedArray()
        val curKey = selectedBrandOverride ?: DeviceGuideProvider.detectCurrentBrandKey()
        val curIdx = DeviceGuideProvider.ALL_BRAND_KEYS.indexOfFirst { it.first == curKey }.coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle("切换查看其他品牌指南")
            .setSingleChoiceItems(labels, curIdx) { d, which ->
                selectedBrandOverride = DeviceGuideProvider.ALL_BRAND_KEYS[which].first
                renderGuide()
                d.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
