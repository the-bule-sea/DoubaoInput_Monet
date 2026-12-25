package com.monet.doubaoime.lsp

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.util.Log
import android.view.View
import android.view.inputmethod.EditorInfo
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import java.lang.reflect.Method

/**
 * 豆包输入法无损动态 Monet 取色模块入口 (libxposed API 102)。
 * 在生命周期早期通过 Android 官方 ResourcesLoader 联合挂载：
 * 1) 纯净最小颜色 + 深色候选词胶囊覆盖表 (loadFromTable + AssetsProvider)
 * 2) 运行时动态生成的高饱和 Monet 皮肤 XML 目录 (loadFromDirectory)
 * 零 Drawable 方法 Hook，免疫 ART 方法内联与跨版本混淆。
 */
class ModuleMain : XposedModule() {

    companion object {
        private const val TAG = "DoubaoMonetLSP"
        private const val TARGET_PKG = "com.bytedance.android.doubaoime"
        private const val IME_APP_CLS = "com.bytedance.android.doubaoime.ImeApplication"
        private const val IME_SERVICE_CLS = "com.bytedance.android.doubaoime.ImeService"
        private const val KEYBOARD_VIEW_CLS = "com.bytedance.android.input.keyboard.KeyboardView"
        private const val KEYBOARD_JNI_CLS = "com.bytedance.android.doubaoime.KeyboardJni"

        @Volatile
        private var hostGetServiceMethod: Method? = null
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        // API 102 初始化逻辑位于 onPackageLoaded
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        if (param.packageName != TARGET_PKG) return
        val cl = param.defaultClassLoader

        hookEarlyLifecycle(cl)
        hookSkinEngine(cl)
    }

    private fun hookEarlyLifecycle(cl: ClassLoader) {
        try {
            val appCls = cl.loadClass(IME_APP_CLS)
            val onCreate = runCatching {
                appCls.getDeclaredMethod("onCreate")
            }.getOrElse {
                Application::class.java.getDeclaredMethod("onCreate")
            }.apply { isAccessible = true }
            hook(onCreate).intercept(ContextMountHooker())
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "Hook ImeApplication.onCreate failed", t)
        }

        try {
            val svcCls = cl.loadClass(IME_SERVICE_CLS)
            val onCreate = runCatching {
                svcCls.getDeclaredMethod("onCreate")
            }.getOrElse {
                InputMethodService::class.java.getDeclaredMethod("onCreate")
            }.apply { isAccessible = true }
            hook(onCreate).intercept(ContextMountHooker())

            runCatching {
                svcCls.getDeclaredMethod("onCreateInputView").apply { isAccessible = true }
            }.getOrNull()?.let { hook(it).intercept(ContextMountHooker()) }

            val onStartInputView = runCatching {
                svcCls.getDeclaredMethod(
                    "onStartInputView",
                    EditorInfo::class.java,
                    Boolean::class.javaPrimitiveType
                )
            }.getOrElse {
                InputMethodService::class.java.getDeclaredMethod(
                    "onStartInputView",
                    EditorInfo::class.java,
                    Boolean::class.javaPrimitiveType
                )
            }.apply { isAccessible = true }
            hook(onStartInputView).intercept(ContextMountHooker())

            runCatching {
                svcCls.getDeclaredMethod("onConfigurationChanged", Configuration::class.java)
                    .apply { isAccessible = true }
            }.getOrNull()?.let { hook(it).intercept(ContextMountHooker()) }
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "Hook ImeService lifecycle failed", t)
        }
    }

    private fun hookSkinEngine(cl: ClassLoader) {
        try {
            val jniCls = cl.loadClass(KEYBOARD_JNI_CLS)
            hostGetServiceMethod = runCatching {
                jniCls.getDeclaredMethod("getService").apply { isAccessible = true }
            }.getOrNull()

            for (m in jniCls.declaredMethods) {
                if (m.name == "prepareKeyboardAsync") {
                    m.isAccessible = true
                    hook(m).intercept(PrepareSkinHooker())
                }
            }
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "Hook KeyboardJni failed", t)
        }

        try {
            val kvCls = cl.loadClass(KEYBOARD_VIEW_CLS)
            val getAssetsMgr = kvCls.getDeclaredMethod("getAssetsMgr").apply { isAccessible = true }
            hook(getAssetsMgr).intercept(PrepareSkinHooker())

            val onConfigChanged = kvCls.getDeclaredMethod("onConfigurationChanged", Configuration::class.java)
                .apply { isAccessible = true }
            hook(onConfigChanged).intercept(ConfigChangedHooker())
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "Hook KeyboardView failed", t)
        }
    }

    private fun getHostService(): Context? {
        return try {
            hostGetServiceMethod?.invoke(null) as? Context
        } catch (_: Throwable) {
            null
        }
    }

    private fun safeEnsureSkin(ctx: Context?): Boolean {
        if (ctx == null) return false
        return try {
            SkinOverlayManager.ensureMounted(ctx)
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "ensureMounted failed", t)
            false
        }
    }

    inner class ContextMountHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            safeEnsureSkin(chain.thisObject as? Context ?: getHostService())
            return chain.proceed()
        }
    }

    inner class PrepareSkinHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            safeEnsureSkin(getHostService())
            return chain.proceed()
        }
    }

    inner class ConfigChangedHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            val view = chain.thisObject as? View
            val ctx = view?.context ?: getHostService()
            val changed = safeEnsureSkin(ctx)
            val result = chain.proceed()
            if (changed && view != null) {
                try {
                    view.invalidate()
                } catch (_: Throwable) {
                }
            }
            return result
        }
    }
}
