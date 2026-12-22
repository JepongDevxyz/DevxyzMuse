package top.niunaijun.blackbox.fake.service;

import android.content.pm.PackageManager;

import java.lang.reflect.Method;

import black.android.app.BRActivityThread;
import black.android.app.BRContextImpl;
import black.android.os.BRServiceManager;
import black.android.permission.BRIPermissionManagerStub;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.fake.service.base.ValueMethodProxy;
import top.niunaijun.blackbox.utils.DiagLog;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


public class IPermissionManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IPermissionManagerProxy";

    private static final String P = "permissionmgr";

    public IPermissionManagerProxy() {
        super(BRServiceManager.get().getService(P));
    }

    @Override
    protected Object getWho() {
        return BRIPermissionManagerStub.get().asInterface(BRServiceManager.get().getService(P));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService("permissionmgr");
        BRActivityThread.getWithException()._set_sPermissionManager(proxyInvocation);
        
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new ValueMethodProxy("addPermissionAsync", true));
        addMethodHook(new ValueMethodProxy("addPermission", true));
        addMethodHook(new ValueMethodProxy("performDexOpt", true));
        addMethodHook(new ValueMethodProxy("performDexOptIfNeeded", false));
        addMethodHook(new ValueMethodProxy("performDexOptSecondary", true));
        addMethodHook(new ValueMethodProxy("addOnPermissionsChangeListener", 0));
        addMethodHook(new ValueMethodProxy("removeOnPermissionsChangeListener", 0));
        addMethodHook(new ValueMethodProxy("checkDeviceIdentifierAccess", false));
        addMethodHook(new PkgMethodProxy("shouldShowRequestPermissionRationale"));
        if (BuildCompat.isOreo()) {
            addMethodHook(new ValueMethodProxy("notifyDexLoad", 0));
            addMethodHook(new ValueMethodProxy("notifyPackageUse", 0));
            addMethodHook(new ValueMethodProxy("setInstantAppCookie", false));
            addMethodHook(new ValueMethodProxy("isInstantApp", false));
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    /**
     * The virtual package name / uid does not exist in the real PMS, so a
     * permission query in guest identity is misjudged as DENIED. WebView
     * initialization reads checkSelfPermission(INTERNET); a DENIED answer
     * sets blockNetworkLoads=true and EVERY page load inside the guest
     * fails with net::ERR_CACHE_MISS (seen 2026-11-09: Meta Account /
     * accountscenter.meta.com inside Muse clones, while the real Muse
     * app loaded it fine). Rewrite the query to the host identity, whose
     * real permissions the PMS can actually answer. Fix ported from
     * ZiTanIOI's fork, which documents this exact error.
     *
     * v1.0.9 (2026-12-22): her video proved ERR_CACHE_MISS STILL happens
     * with the rewrite in place, so some check path either bypasses the
     * rewrite or the rewrite misses (e.g. the Android 14+ device-aware
     * checkPermissionForDevice, which was not hooked at all). For the
     * two normal network permissions the answer is simply GRANTED -
     * truthful, since the host app holds them and guest traffic
     * physically runs under the host uid - on EVERY query door, with a
     * once-per-door DiagLog line so the next phone test proves which
     * door WebView actually used.
     */
    private static boolean isNetworkPermission(String permission) {
        return "android.permission.INTERNET".equals(permission)
                || "android.permission.ACCESS_NETWORK_STATE".equals(permission);
    }

    private static final java.util.Set<String> sLoggedPermDoors =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private static void logNetworkGrant(String door, String permission) {
        if (sLoggedPermDoors.add(door + ":" + permission)) {
            DiagLog.log("perm-fix: " + permission + " granted via " + door);
        }
    }

    private static String permissionArg(Object[] args) {
        return args != null && args.length > 0 && args[0] instanceof String
                ? (String) args[0] : null;
    }

    @ProxyMethod("checkPermission")
    public static class CheckPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = permissionArg(args);
            if (isNetworkPermission(permission)) {
                logNetworkGrant("PermissionManager.checkPermission", permission);
                return PackageManager.PERMISSION_GRANTED;
            }
            MethodParameterUtils.replaceFirstAppPkg(args);
            MethodParameterUtils.replaceAppUid(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("checkUidPermission")
    public static class CheckUidPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = permissionArg(args);
            if (isNetworkPermission(permission)) {
                logNetworkGrant("PermissionManager.checkUidPermission", permission);
                return PackageManager.PERMISSION_GRANTED;
            }
            MethodParameterUtils.replaceAppUid(args);
            return method.invoke(who, args);
        }
    }

    // Android 14+ device-aware variants; unhooked before v1.0.9, so a
    // guest-identity query went straight to the real PMS and read DENIED.
    @ProxyMethod("checkPermissionForDevice")
    public static class CheckPermissionForDevice extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = permissionArg(args);
            if (isNetworkPermission(permission)) {
                logNetworkGrant("PermissionManager.checkPermissionForDevice", permission);
                return PackageManager.PERMISSION_GRANTED;
            }
            MethodParameterUtils.replaceAppUid(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("checkUidPermissionForDevice")
    public static class CheckUidPermissionForDevice extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = permissionArg(args);
            if (isNetworkPermission(permission)) {
                logNetworkGrant("PermissionManager.checkUidPermissionForDevice", permission);
                return PackageManager.PERMISSION_GRANTED;
            }
            MethodParameterUtils.replaceAppUid(args);
            return method.invoke(who, args);
        }
    }

}
