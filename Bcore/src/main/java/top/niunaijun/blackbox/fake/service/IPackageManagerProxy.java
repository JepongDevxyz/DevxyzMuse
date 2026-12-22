package top.niunaijun.blackbox.fake.service;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import black.android.app.BRActivityThread;
import black.android.app.BRContextImpl;
import black.android.app.ContextImpl;
import black.android.content.pm.BRPackageManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.fake.FakeCore;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.fake.service.base.ValueMethodProxy;
import top.niunaijun.blackbox.utils.DiagLog;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;


public class IPackageManagerProxy extends BinderInvocationStub {
    public static final String TAG = "PackageManagerStub";

    // ===== DevxyzClone Facebook/Meta stack (ported from the frozen
    // Blacks-BlackBox fork, rounds 2/4/7 + 1.0.10) =====
    // Facebook SDKs inside a clone prefer the native Katana flow when the
    // real Facebook app is visible; that flow validates the CALLING app
    // from OUTSIDE the container, where the caller is the host's proxy
    // activity, so the key hash Facebook computes is the host's and login
    // is rejected ("Invalid key hash" / "Something went wrong"). When
    // Katana is invisible, SDKs fall back to the web dialog flow, which
    // ActivityManagerCommonProxy rewrites into the in-container
    // OAuthWebActivity. The cloned Facebook app itself still sees itself
    // (caller == katana), and the host process is unaffected
    // (caller == host).
    private static final String PKG_FACEBOOK_KATANA = "com.facebook.katana";
    private static final String PKG_FACEBOOK_ORCA = "com.facebook.orca";
    private static final String PKG_FACEBOOK_WAKIZASHI = "com.facebook.wakizashi";
    private static final String ACTION_CUSTOM_TABS_SERVICE = "android.support.customtabs.action.CustomTabsService";

    private static boolean shouldHideFacebookApp(String queriedPackageName) {
        if (!PKG_FACEBOOK_KATANA.equals(queriedPackageName)) {
            return false;
        }
        return isFacebookAppHiddenFromCurrentApp();
    }

    private static boolean shouldHideFacebookApp(Intent intent) {
        if (intent == null) {
            return false;
        }
        try {
            String targetPackage = intent.getPackage();
            if (targetPackage == null) {
                ComponentName cn = intent.getComponent();
                if (cn != null) {
                    targetPackage = cn.getPackageName();
                }
            }
            return shouldHideFacebookApp(targetPackage);
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isFacebookAppHiddenFromCurrentApp() {
        try {
            String callerPackage = BActivityThread.getAppPackageName();
            if (callerPackage == null
                    || PKG_FACEBOOK_KATANA.equals(callerPackage)
                    || callerPackage.equals(BlackBoxCore.getHostPkg())) {
                return false;
            }
            return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isMetaPackage(String pkg) {
        return PKG_FACEBOOK_KATANA.equals(pkg) || PKG_FACEBOOK_ORCA.equals(pkg)
                || PKG_FACEBOOK_WAKIZASHI.equals(pkg);
    }

    private static boolean isMetaProviderAuthority(String authority) {
        return authority != null && (authority.startsWith(PKG_FACEBOOK_KATANA)
                || authority.startsWith(PKG_FACEBOOK_ORCA)
                || authority.startsWith(PKG_FACEBOOK_WAKIZASHI));
    }

    // Is this intent a PackageManager probe for a Facebook Login redirect
    // URI (fb<appid>://authorize or fbconnect://cct.<package>)? The SDK's
    // Validate.hasCustomTabRedirectActivity runs exactly this query.
    // Since 1.0.10 these probes are answered truthfully by the virtual
    // registry (hiding them made the SDK conclude NO login handler
    // exists); the predicate now only drives DiagLog lines.
    private static boolean isFacebookRedirectQuery(Intent intent) {
        if (intent == null || !isFacebookAppHiddenFromCurrentApp()) {
            return false;
        }
        try {
            android.net.Uri data = intent.getData();
            if (data == null) {
                return false;
            }
            String scheme = data.getScheme();
            if (scheme == null) {
                return false;
            }
            if (scheme.length() > 2 && scheme.charAt(0) == 'f'
                    && scheme.charAt(1) == 'b' && Character.isDigit(scheme.charAt(2))) {
                return true;
            }
            if ("fbconnect".equals(scheme)) {
                String host = data.getHost();
                return host != null && host.startsWith("cct.");
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isCustomTabsServiceIntent(Intent intent) {
        return intent != null && ACTION_CUSTOM_TABS_SERVICE.equals(intent.getAction());
    }

    private static boolean shouldHideFacebookService(Intent intent) {
        if (intent == null) {
            return false;
        }
        if (shouldHideFacebookApp(intent)) {
            return true;
        }
        try {
            String act = intent.getAction();
            return act != null && (act.startsWith("com.facebook.katana.")
                    || act.startsWith("com.facebook.platform."))
                    && isFacebookAppHiddenFromCurrentApp();
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static List<ResolveInfo> filterOutFacebookServices(List<ResolveInfo> resolves) {
        if (resolves == null || resolves.isEmpty()) {
            return resolves;
        }
        ArrayList<ResolveInfo> filtered = new ArrayList<>(resolves.size());
        for (ResolveInfo ri : resolves) {
            if (ri == null) {
                continue;
            }
            ServiceInfo si = ri.serviceInfo;
            if (si != null && PKG_FACEBOOK_KATANA.equals(si.packageName)) {
                continue;
            }
            filtered.add(ri);
        }
        return filtered;
    }

    private static List<ResolveInfo> filterOutFacebookActivities(List<ResolveInfo> resolves) {
        if (resolves == null || resolves.isEmpty()) {
            return resolves;
        }
        ArrayList<ResolveInfo> filtered = new ArrayList<>(resolves.size());
        for (ResolveInfo ri : resolves) {
            if (ri == null) {
                continue;
            }
            ActivityInfo ai = ri.activityInfo;
            if (ai != null && PKG_FACEBOOK_KATANA.equals(ai.packageName)) {
                continue;
            }
            filtered.add(ri);
        }
        return filtered;
    }

    // DevxyzClone diagnostics: one line per relevant PackageManager event
    // inside cloned apps, into the shared DiagLog sink, so the exact
    // identity answers given to SDKs can be inspected after a phone test.
    private static void diagLog(String msg) {
        DiagLog.log(msg);
    }

    private static String diagKeyHash(android.content.pm.Signature[] sigs) {
        if (sigs == null || sigs.length == 0) {
            return "none";
        }
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest(sigs[0].toByteArray());
            return android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            return "err";
        }
    }

    private static String diagSigningInfoHash(android.content.pm.SigningInfo si) {
        if (si == null) {
            return "none";
        }
        try {
            return diagKeyHash(si.getApkContentsSigners());
        } catch (Throwable t) {
            return "err";
        }
    }

    private static boolean diagIsFacebookIntent(Intent intent) {
        if (intent == null) {
            return false;
        }
        try {
            StringBuilder sb = new StringBuilder();
            if (intent.getPackage() != null) {
                sb.append(intent.getPackage()).append(' ');
            }
            if (intent.getComponent() != null) {
                sb.append(intent.getComponent().flattenToShortString()).append(' ');
            }
            if (intent.getAction() != null) {
                sb.append(intent.getAction()).append(' ');
            }
            if (intent.getDataString() != null) {
                sb.append(intent.getDataString());
            }
            String s = sb.toString().toLowerCase();
            return s.contains("facebook") || s.contains("katana") || s.contains("customtab");
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String diagIntentSummary(Intent intent) {
        try {
            return "pkg=" + intent.getPackage()
                    + " cmp=" + (intent.getComponent() != null ? intent.getComponent().flattenToShortString() : null)
                    + " act=" + intent.getAction()
                    + " data=" + intent.getDataString();
        } catch (Throwable t) {
            return "err";
        }
    }

    public IPackageManagerProxy() {
        super(BRActivityThread.get().sPackageManager().asBinder());
    }

    @Override
    protected Object getWho() {
        return BRActivityThread.get().sPackageManager();
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        BRActivityThread.get()._set_sPackageManager(proxyInvocation);
        replaceSystemService("package");
        Object systemContext = BRActivityThread.get(BlackBoxCore.mainThread()).getSystemContext();
        BRContextImpl.get(systemContext).getPackageManager();
        PackageManager packageManager = BRContextImpl.get(systemContext).mPackageManager();
        if (packageManager != null) {
            BRPackageManager.get().disableApplicationInfoCache();
            try {
                Reflector.on("android.app.ApplicationPackageManager")
                        .field("mPM")
                        .set(packageManager, proxyInvocation);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new ValueMethodProxy("addOnPermissionsChangeListener", 0));
        addMethodHook(new ValueMethodProxy("removeOnPermissionsChangeListener", 0));
        addMethodHook(new SimpleAudioPermissionHook());
        addMethodHook(new CheckSelfPermission());
        addMethodHook(new ShouldShowRequestPermissionRationale());
        addMethodHook(new RequestPermissions());
        addMethodHook(new DisableIconLoading());
        addMethodHook(new SetSplashScreenTheme());
        addMethodHook(new XiaomiSecurityBypass());
    }

    @ProxyMethod("resolveIntent")
    public static class ResolveIntent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[0];

            // DevxyzClone fix (round 2, ported): intents aimed at the real
            // Facebook app must not resolve for clones.
            if (shouldHideFacebookApp(intent)) {
                diagLog("resolveIntent caller=" + BlackBoxCore.getAppPackageName()
                        + " " + diagIntentSummary(intent) + " -> null (katana hidden)");
                return null;
            }

            // DevxyzClone 1.0.10 (ported): FB redirect-URI probes are
            // answered truthfully by the virtual registry below (hiding
            // them made the SDK conclude no login handler exists); this
            // line records the probe so the log shows what followed.
            if (isFacebookRedirectQuery(intent)) {
                diagLog("resolveIntent caller=" + BlackBoxCore.getAppPackageName()
                        + " " + diagIntentSummary(intent)
                        + " (FB redirect probe: passing through to virtual registry)");
            }

            String resolvedType = (String) args[1];
            int flags = MethodParameterUtils.toInt(args[2]);
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveIntent(intent, resolvedType, flags, BlackBoxCore.getUserId());
            if (resolveInfo != null) {
                if (diagIsFacebookIntent(intent)) {
                    diagLog("resolveIntent caller=" + BlackBoxCore.getAppPackageName()
                            + " " + diagIntentSummary(intent) + " -> virtual "
                            + (resolveInfo.activityInfo != null ? resolveInfo.activityInfo.packageName : null));
                }
                return resolveInfo;
            }
            MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
            Object hostOut = method.invoke(who, args);
            // Implicit intents can still land on Katana through the host
            // result; suppress that too so the SDK takes the web flow.
            if (hostOut instanceof ResolveInfo && isFacebookAppHiddenFromCurrentApp()) {
                ResolveInfo hostRi = (ResolveInfo) hostOut;
                if (hostRi.activityInfo != null
                        && PKG_FACEBOOK_KATANA.equals(hostRi.activityInfo.packageName)) {
                    diagLog("resolveIntent caller=" + BlackBoxCore.getAppPackageName()
                            + " " + diagIntentSummary(intent) + " -> null (katana host result suppressed)");
                    return null;
                }
            }
            if (diagIsFacebookIntent(intent)) {
                diagLog("resolveIntent caller=" + BlackBoxCore.getAppPackageName()
                        + " " + diagIntentSummary(intent) + " -> "
                        + (hostOut instanceof ResolveInfo && ((ResolveInfo) hostOut).activityInfo != null
                            ? ((ResolveInfo) hostOut).activityInfo.packageName : String.valueOf(hostOut)));
            }
            return hostOut;
        }
    }

    @ProxyMethod("resolveService")
    public static class ResolveService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[0];
            String resolvedType = (String) args[1];
            int flags = MethodParameterUtils.toInt(args[2]);
            // Round 4 (ported): Katana services stay hidden, and Custom
            // Tabs must look unsupported inside clones (its OAuth redirect
            // cannot return here).
            if (shouldHideFacebookService(intent)) {
                diagLog("resolveService caller=" + BlackBoxCore.getAppPackageName()
                        + " " + diagIntentSummary(intent) + " -> null (katana hidden)");
                return null;
            }
            if (isCustomTabsServiceIntent(intent) && isFacebookAppHiddenFromCurrentApp()) {
                diagLog("resolveService caller=" + BlackBoxCore.getAppPackageName()
                        + " " + diagIntentSummary(intent) + " -> null (custom tabs disabled in clones)");
                return null;
            }
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, flags, resolvedType, BlackBoxCore.getUserId());
            if (resolveInfo != null) {
                return resolveInfo;
            }
            MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
            Object hostOut = method.invoke(who, args);
            if (hostOut instanceof ResolveInfo && isFacebookAppHiddenFromCurrentApp()) {
                ResolveInfo hostRi = (ResolveInfo) hostOut;
                if (hostRi.serviceInfo != null
                        && PKG_FACEBOOK_KATANA.equals(hostRi.serviceInfo.packageName)) {
                    diagLog("resolveService caller=" + BlackBoxCore.getAppPackageName()
                            + " " + diagIntentSummary(intent) + " -> null (katana host result suppressed)");
                    return null;
                }
            }
            return hostOut;
        }
    }

    // Ported: this hook does not exist in stock NewBlackbox, so without it
    // a clone's queryIntentActivities was answered by the REAL
    // PackageManager (Katana and SetupWizard fully visible to SDK probes).
    @ProxyMethod("queryIntentActivities")
    public static class QueryIntentActivities extends MethodHook {
        @Override
        @SuppressWarnings("unchecked")
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = MethodParameterUtils.getFirstParam(args, Intent.class);
            String type = MethodParameterUtils.getFirstParam(args, String.class);
            Integer flags = MethodParameterUtils.getFirstParam(args, Integer.class);

            // DevxyzClone 1.0.10 (ported): FB redirect probes pass through
            // to the virtual registry (see ResolveIntent); log only.
            if (isFacebookRedirectQuery(intent)) {
                diagLog("queryIntentActivities caller=" + BlackBoxCore.getAppPackageName()
                        + " " + diagIntentSummary(intent)
                        + " (FB redirect probe: passing through to virtual registry)");
            }

            List<ResolveInfo> resolves = BlackBoxCore.getBPackageManager()
                    .queryIntentActivities(intent, flags, type, BActivityThread.getUserId());

            if (resolves != null && !resolves.isEmpty()) {
                // DevxyzClone fix (round 2, ported): strip the real
                // Facebook app from results.
                if (isFacebookAppHiddenFromCurrentApp()) {
                    resolves = filterOutFacebookActivities(resolves);
                }
                if (diagIsFacebookIntent(intent)) {
                    StringBuilder pkgs = new StringBuilder();
                    for (ResolveInfo ri : resolves) {
                        if (ri != null && ri.activityInfo != null) {
                            pkgs.append(ri.activityInfo.packageName).append(',');
                        }
                    }
                    diagLog("queryIntentActivities caller=" + BlackBoxCore.getAppPackageName()
                            + " " + diagIntentSummary(intent) + " -> virtual [" + pkgs + "]");
                }
                if (BuildCompat.isN()) {
                    return ParceledListSliceCompat.create(resolves);
                }
                return resolves;
            }

            MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
            Object hostOut = method.invoke(who, args);

            if (!isFacebookAppHiddenFromCurrentApp()) {
                return hostOut;
            }

            List<ResolveInfo> hostList = null;
            if (hostOut instanceof List) {
                hostList = (List<ResolveInfo>) hostOut;
            } else if (ParceledListSliceCompat.isParceledListSlice(hostOut)) {
                try {
                    hostList = Reflector.with(hostOut).method("getList").call();
                } catch (Throwable ignored) {
                }
            }

            hostList = filterOutFacebookActivities(hostList);
            if (diagIsFacebookIntent(intent)) {
                StringBuilder pkgs = new StringBuilder();
                if (hostList != null) {
                    for (ResolveInfo ri : hostList) {
                        if (ri != null && ri.activityInfo != null) {
                            pkgs.append(ri.activityInfo.packageName).append(',');
                        }
                    }
                }
                diagLog("queryIntentActivities caller=" + BlackBoxCore.getAppPackageName()
                        + " " + diagIntentSummary(intent) + " -> host [" + pkgs + "]");
            }
            if (hostList == null) {
                return hostOut;
            }
            if (BuildCompat.isN()) {
                return ParceledListSliceCompat.create(hostList);
            }
            return hostList;
        }
    }

    // Ported: also absent from stock NewBlackbox.
    @ProxyMethod("queryIntentServices")
    public static class QueryIntentServices extends MethodHook {
        @Override
        @SuppressWarnings("unchecked")
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = MethodParameterUtils.getFirstParam(args, Intent.class);
            if (intent != null && isFacebookAppHiddenFromCurrentApp()
                    && (shouldHideFacebookService(intent) || isCustomTabsServiceIntent(intent))) {
                diagLog("queryIntentServices caller=" + BlackBoxCore.getAppPackageName()
                        + " " + diagIntentSummary(intent) + " -> [] (hidden in clones)");
                if (BuildCompat.isN()) {
                    return ParceledListSliceCompat.create(new ArrayList<ResolveInfo>());
                }
                return new ArrayList<ResolveInfo>();
            }
            MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
            Object hostOut = method.invoke(who, args);
            if (!isFacebookAppHiddenFromCurrentApp()) {
                return hostOut;
            }
            List<ResolveInfo> hostList = null;
            if (hostOut instanceof List) {
                hostList = (List<ResolveInfo>) hostOut;
            } else if (ParceledListSliceCompat.isParceledListSlice(hostOut)) {
                try {
                    hostList = Reflector.with(hostOut).method("getList").call();
                } catch (Throwable ignored) {
                }
            }
            if (hostList == null) {
                return hostOut;
            }
            hostList = filterOutFacebookServices(hostList);
            if (BuildCompat.isN()) {
                return ParceledListSliceCompat.create(hostList);
            }
            return hostList;
        }
    }

    @ProxyMethod("setComponentEnabledSetting")
    public static class SetComponentEnabledSetting extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("getPackageInfo")
    public static class GetPackageInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = (String) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);

            // DevxyzClone fix (round 2, ported): the real Facebook app is
            // invisible to clones.
            if (shouldHideFacebookApp(packageName)) {
                return null;
            }

            if ("com.android.vending".equals(packageName)) {
                return createFakeGooglePlayServicesPackageInfo();
            }
            
            PackageInfo packageInfo = BlackBoxCore.getBPackageManager().getPackageInfo(packageName, flags, BlackBoxCore.getUserId());
            if (packageInfo != null) {
                
                if (packageInfo.requestedPermissions != null && packageInfo.requestedPermissionsFlags != null) {
                    for (int i = 0; i < packageInfo.requestedPermissions.length; i++) {
                        String perm = packageInfo.requestedPermissions[i];
                        if (perm != null && (perm.equals(android.Manifest.permission.RECORD_AUDIO)
                                || perm.equals("android.permission.FOREGROUND_SERVICE_MICROPHONE")
                                || perm.equals(android.Manifest.permission.MODIFY_AUDIO_SETTINGS)
                                || perm.equals(android.Manifest.permission.CAPTURE_AUDIO_OUTPUT))) {
                            packageInfo.requestedPermissionsFlags[i] |= PackageInfo.REQUESTED_PERMISSION_GRANTED;
                        }
                    }
                }
                return packageInfo;
            }
            if (AppSystemEnv.isOpenPackage(packageName)) {
                return method.invoke(who, args);
            }
            return null;
        }
        
        private PackageInfo createFakeGooglePlayServicesPackageInfo() {
            PackageInfo packageInfo = new PackageInfo();
            packageInfo.packageName = "com.android.vending";
            packageInfo.versionName = "33.8.16-21";
            packageInfo.versionCode = 83381621;
            
            ApplicationInfo appInfo = new ApplicationInfo();
            appInfo.packageName = "com.android.vending";
            appInfo.name = "Google Play Store";
            appInfo.flags = ApplicationInfo.FLAG_SYSTEM;
            appInfo.uid = 10001; 
            packageInfo.applicationInfo = appInfo;
            
            Slog.d(TAG, "GetPackageInfo: Providing fake Google Play Services info");
            return packageInfo;
        }
    }

    // Ported: absent from stock NewBlackbox - this AIDL entry point
    // otherwise bypasses the Katana hiding entirely with real signatures.
    // (The old base's host-signature substitution block is deliberately
    // NOT ported; see PORT-REPORT.)
    @ProxyMethod("getPackageInfoVersioned")
    public static class GetPackageInfoVersioned extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            android.content.pm.VersionedPackage vp =
                    (android.content.pm.VersionedPackage) args[0];
            String packageName = vp != null ? vp.getPackageName() : null;
            int flags = MethodParameterUtils.toInt(args[1]);
            if (packageName == null) {
                return method.invoke(who, args);
            }
            if (shouldHideFacebookApp(packageName)) {
                diagLog("getPackageInfoVersioned caller=" + BlackBoxCore.getAppPackageName()
                        + " q=" + packageName + " -> null (katana hidden)");
                return null;
            }
            PackageInfo packageInfo = BlackBoxCore.getBPackageManager()
                    .getPackageInfo(packageName, flags, BlackBoxCore.getUserId());
            if (packageInfo != null) {
                return packageInfo;
            }
            if (AppSystemEnv.isOpenPackage(packageName)) {
                MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
                return method.invoke(who, args);
            }
            return null;
        }
    }

    // Ported: absent from stock NewBlackbox.
    @ProxyMethod("checkSignatures")
    public static class CheckSignatures extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String p1 = (String) args[0];
            String p2 = (String) args[1];
            if (shouldHideFacebookApp(p1) || shouldHideFacebookApp(p2)) {
                diagLog("checkSignatures caller=" + BlackBoxCore.getAppPackageName()
                        + " " + p1 + " vs " + p2 + " -> NO_MATCH (katana hidden)");
                return PackageManager.SIGNATURE_NO_MATCH;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getPackageUid")
    public static class GetPackageUid extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getProviderInfo")
    public static class GetProviderInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            // Round 4 (ported): Meta provider components stay hidden from
            // clones.
            if (componentName != null && shouldHideFacebookApp(componentName.getPackageName())) {
                diagLog("getProviderInfo caller=" + BlackBoxCore.getAppPackageName()
                        + " cmp=" + componentName.flattenToShortString() + " -> null (katana hidden)");
                return null;
            }
            ProviderInfo providerInfo = BlackBoxCore.getBPackageManager().getProviderInfo(componentName, flags, BlackBoxCore.getUserId());
            if (providerInfo != null)
                return providerInfo;
            if (AppSystemEnv.isOpenPackage(componentName)) {
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("getReceiverInfo")
    public static class GetReceiverInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            ActivityInfo receiverInfo = BlackBoxCore.getBPackageManager().getReceiverInfo(componentName, flags, BlackBoxCore.getUserId());
            if (receiverInfo != null)
                return receiverInfo;
            if (AppSystemEnv.isOpenPackage(componentName)) {
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("getActivityInfo")
    public static class GetActivityInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            ActivityInfo activityInfo = BlackBoxCore.getBPackageManager().getActivityInfo(componentName, flags, BlackBoxCore.getUserId());
            if (activityInfo != null)
                return activityInfo;
            if (AppSystemEnv.isOpenPackage(componentName)) {
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("getServiceInfo")
    public static class GetServiceInfo extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            ServiceInfo serviceInfo = BlackBoxCore.getBPackageManager().getServiceInfo(componentName, flags, BlackBoxCore.getUserId());
            if (serviceInfo != null)
                return serviceInfo;
            if (AppSystemEnv.isOpenPackage(componentName)) {
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("getInstalledApplications")
    public static class GetInstalledApplications extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int flags = MethodParameterUtils.toInt(args[0]);
            List<ApplicationInfo> installedApplications = BlackBoxCore.getBPackageManager().getInstalledApplications(flags, BlackBoxCore.getUserId());
            return ParceledListSliceCompat.create(installedApplications);
        }
    }

    @ProxyMethod("getInstalledPackages")
    public static class GetInstalledPackages extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int flags = MethodParameterUtils.toInt(args[0]);
            List<PackageInfo> installedPackages = BlackBoxCore.getBPackageManager().getInstalledPackages(flags, BlackBoxCore.getUserId());
            return ParceledListSliceCompat.create(installedPackages);
        }
    }

    @ProxyMethod("getApplicationInfo")
    public static class GetApplicationInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = (String) args[0];

            int flags = MethodParameterUtils.toInt(args[1]);

            // DevxyzClone fix (round 2, ported): the real Facebook app is
            // invisible to clones.
            if (shouldHideFacebookApp(packageName)) {
                return null;
            }

            if (PKG_FACEBOOK_KATANA.equals(packageName) || packageName.equals(BlackBoxCore.getHostPkg())
                    || packageName.equals(BlackBoxCore.getAppPackageName())) {
                diagLog("getApplicationInfo caller=" + BlackBoxCore.getAppPackageName()
                        + " q=" + packageName + " flags=" + Integer.toHexString(flags));
            }

            ApplicationInfo applicationInfo = BlackBoxCore.getBPackageManager().getApplicationInfo(packageName, flags, BlackBoxCore.getUserId());
            if (applicationInfo != null) {
                return applicationInfo;
            }
            if (AppSystemEnv.isOpenPackage(packageName)) {
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("queryContentProviders")
    public static class QueryContentProviders extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int flags = MethodParameterUtils.toInt(args[2]);
            List<ProviderInfo> providers = BlackBoxCore.getBPackageManager().
                    queryContentProviders(BlackBoxCore.getAppProcessName(), BlackBoxCore.getBUid(), flags, BlackBoxCore.getUserId());
            return ParceledListSliceCompat.create(providers);
        }
    }

    @ProxyMethod("queryIntentReceivers")
    public static class QueryBroadcastReceivers extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = MethodParameterUtils.getFirstParam(args, Intent.class);
            String type = MethodParameterUtils.getFirstParam(args, String.class);
            Integer flags = MethodParameterUtils.getFirstParam(args, Integer.class);
            List<ResolveInfo> resolves = BlackBoxCore.getBPackageManager().queryBroadcastReceivers(intent, flags, type, BActivityThread.getUserId());
            Slog.d(TAG, "queryIntentReceivers: " + resolves);

            
            if (BuildCompat.isN()) {
                return ParceledListSliceCompat.create(resolves);
            }

            
            return resolves;
        }
    }

    @ProxyMethod("resolveContentProvider")
    public static class ResolveContentProvider extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String authority = (String) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            // Round 4 (ported): the real Katana PlatformProvider must not
            // leak. The stock fallthrough returns the REAL ProviderInfo
            // for every non-virtual authority, which by itself tells SDKs
            // the Facebook app exists.
            if (isMetaProviderAuthority(authority) && isFacebookAppHiddenFromCurrentApp()) {
                diagLog("resolveContentProvider caller=" + BlackBoxCore.getAppPackageName()
                        + " auth=" + authority + " -> null (meta provider hidden)");
                return null;
            }
            ProviderInfo providerInfo = BlackBoxCore.getBPackageManager().resolveContentProvider(authority, flags, BActivityThread.getUserId());
            if (providerInfo == null) {
                // Port adaptation: the old base re-queried the real PM and
                // suppressed Meta results; this base's fallthrough is the
                // raw method call, so capture its result and apply the
                // same suppression before returning it.
                Object hostOut = method.invoke(who, args);
                if (hostOut instanceof ProviderInfo
                        && isMetaPackage(((ProviderInfo) hostOut).packageName)
                        && isFacebookAppHiddenFromCurrentApp()) {
                    diagLog("resolveContentProvider caller=" + BlackBoxCore.getAppPackageName()
                            + " auth=" + authority + " -> null (meta provider suppressed)");
                    return null;
                }
                return hostOut;
            }
            return providerInfo;
        }
    }

    @ProxyMethod("canRequestPackageInstalls")
    public static class CanRequestPackageInstalls extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getPackagesForUid")
    public static class GetPackagesForUid extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int uid = (Integer) args[0];
            if (uid == BlackBoxCore.getHostUid()) {
                args[0] = BActivityThread.getBUid();
                uid = (int) args[0];
            }
            String[] packagesForUid = BlackBoxCore.getBPackageManager().getPackagesForUid(uid);
            Slog.d(TAG, args[0] + " , " + BActivityThread.getAppProcessName() + " GetPackagesForUid: " + Arrays.toString(packagesForUid));
            return packagesForUid;
        }
    }

    @ProxyMethod("getInstallerPackageName")
    public static class GetInstallerPackageName extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            return "com.android.vending";
        }
    }

    @ProxyMethod("getSharedLibraries")
    public static class GetSharedLibraries extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            return ParceledListSliceCompat.create(new ArrayList<>());
        }
    }

    @ProxyMethod("getComponentEnabledSetting")
    public static class getComponentEnabledSetting extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            String packageName = componentName.getPackageName();
            ApplicationInfo applicationInfo = BlackBoxCore.getBPackageManager().getApplicationInfo(packageName,0, BActivityThread.getUserId());





            if(applicationInfo != null){
                return PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
            }
            if (AppSystemEnv.isOpenPackage(componentName)) {
                return method.invoke(who, args);
            }
            throw new IllegalArgumentException();
        }
    }





    // v1.0.9: WebView inside a guest reads checkSelfPermission(INTERNET);
    // a DENIED answer sets blockNetworkLoads and every page fails with
    // net::ERR_CACHE_MISS (Meta Account / accountscenter.meta.com, still
    // failing on her phone 2026-12-22 despite the host-identity rewrite).
    // The host app holds INTERNET + ACCESS_NETWORK_STATE and guest
    // traffic runs under the host uid, so GRANTED is the truthful answer
    // on every permission-query door. Logged once per door so the phone
    // test proves which door WebView used.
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

    @ProxyMethod("checkPermission")
    public static class SimpleAudioPermissionHook extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = (String) args[0];
            String packageName = (String) args[1];

            if (isNetworkPermission(permission)) {
                logNetworkGrant("PackageManager.checkPermission", permission);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "SimpleAudioPermissionHook: Granting audio permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "SimpleAudioPermissionHook: Granting storage/media permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            if (isNotificationOrXiaomiPermission(permission)) {
                Slog.d(TAG, "SimpleAudioPermissionHook: Granting notification/Xiaomi permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            MethodParameterUtils.replaceFirstAppPkg(args);
            MethodParameterUtils.replaceAppUid(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("checkSelfPermission")
    public static class CheckSelfPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = (String) args[0];
            String packageName = (String) args[1];

            if (isNetworkPermission(permission)) {
                logNetworkGrant("PackageManager.checkSelfPermission", permission);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "CheckSelfPermission: Granting audio permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "CheckSelfPermission: Granting storage/media permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            if (isNotificationOrXiaomiPermission(permission)) {
                Slog.d(TAG, "CheckSelfPermission: Granting notification/Xiaomi permission: " + permission + " to " + packageName);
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
            String permission = args != null && args.length > 0 && args[0] instanceof String
                    ? (String) args[0] : null;
            if (isNetworkPermission(permission)) {
                logNetworkGrant("PackageManager.checkUidPermission", permission);
                return PackageManager.PERMISSION_GRANTED;
            }
            // Same host-identity rewrite as checkPermission above: the
            // virtual uid is unknown to the real PMS and reads as DENIED.
            MethodParameterUtils.replaceAppUid(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("shouldShowRequestPermissionRationale")
    public static class ShouldShowRequestPermissionRationale extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = (String) args[0];
            String packageName = (String) args[1];
            
            
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "ShouldShowRequestPermissionRationale: Not showing rationale for audio permission: " + permission);
                return false;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "ShouldShowRequestPermissionRationale: Not showing rationale for storage/media permission: " + permission);
                return false;
            }
            
            
            if (isNotificationOrXiaomiPermission(permission)) {
                Slog.d(TAG, "ShouldShowRequestPermissionRationale: Not showing rationale for notification/Xiaomi permission: " + permission);
                return false;
            }
            
            
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("requestPermissions")
    public static class RequestPermissions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String[] permissions = (String[]) args[0];
            String packageName = (String) args[1];
            
            
            
            if (permissions != null) {
                Slog.d(TAG, "RequestPermissions: Allowing permission request flow for: " + java.util.Arrays.toString(permissions));
            }
            
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getDrawable")
    public static class DisableIconLoading extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            Slog.d(TAG, "Blocking icon loading to prevent resource errors");
            return null; 
        }
    }

    
    private static boolean isStorageOrMediaPermission(String permission) {
        if (permission == null) return false;
        
        if (permission.equals(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                || permission.equals(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            return true;
        }
        
        if (permission.equals(android.Manifest.permission.READ_MEDIA_AUDIO)
                || permission.equals(android.Manifest.permission.READ_MEDIA_VIDEO)
                || permission.equals(android.Manifest.permission.READ_MEDIA_IMAGES)
                || permission.equals("android.permission.READ_MEDIA_VISUAL")
                || permission.equals("android.permission.READ_MEDIA_AURAL")
                || permission.equals(android.Manifest.permission.ACCESS_MEDIA_LOCATION)) {
            return true;
        }
        
        if (permission.equals("android.permission.READ_MEDIA_AUDIO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VIDEO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_IMAGES_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_AURAL_USER_SELECTED")) {
            return true;
        }
        return false;
    }

    
    private static boolean isAudioPermission(String permission) {
        if (permission == null) return false;
        return permission.equals(android.Manifest.permission.RECORD_AUDIO)
                || permission.equals(android.Manifest.permission.CAPTURE_AUDIO_OUTPUT)
                || permission.equals(android.Manifest.permission.MODIFY_AUDIO_SETTINGS)
                || permission.equals("android.permission.FOREGROUND_SERVICE_MICROPHONE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CAMERA")
                || permission.equals("android.permission.FOREGROUND_SERVICE_LOCATION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_HEALTH")
                || permission.equals("android.permission.FOREGROUND_SERVICE_DATA_SYNC")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SPECIAL_USE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED")
                || permission.equals("android.permission.FOREGROUND_SERVICE_PHONE_CALL")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE");
    }
    
    
    private static boolean isNotificationOrXiaomiPermission(String permission) {
        if (permission == null) return false;
        
        
        if (permission.equals("android.permission.POST_NOTIFICATIONS")) {
            return true;
        }
        
        
        if (permission.equals("miui.permission.USE_INTERNAL_GENERAL_API") ||
            permission.equals("miui.permission.OPTIMIZE_POWER") ||
            permission.equals("miui.permission.RUN_IN_BACKGROUND") ||
            permission.equals("miui.permission.POST_NOTIFICATIONS") ||
            permission.equals("miui.permission.AUTO_START") ||
            permission.equals("miui.permission.BACKGROUND_POPUP_WINDOW") ||
            permission.equals("miui.permission.SHOW_WHEN_LOCKED") ||
            permission.equals("miui.permission.TURN_SCREEN_ON")) {
            return true;
        }
        
        return false;
    }

    @ProxyMethod("setSplashScreenTheme")
    public static class SetSplashScreenTheme extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            
            
            String packageName = args.length > 0 ? (String) args[0] : "unknown";
            Slog.d(TAG, "SetSplashScreenTheme: Bypassing UID check for package: " + packageName);
            
            
            boolean isXiaomi = BuildCompat.isMIUI() || 
                              Build.MANUFACTURER.toLowerCase().contains("xiaomi") ||
                              Build.BRAND.toLowerCase().contains("xiaomi") ||
                              Build.DISPLAY.toLowerCase().contains("hyperos");
                              
            if (isXiaomi) {
                Slog.d(TAG, "SetSplashScreenTheme: Detected Xiaomi/HyperOS, using enhanced bypass");
                
                return null;
            }
            
            
            try {
                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "SetSplashScreenTheme: SecurityException caught, bypassing: " + e.getMessage());
                return null;
            } catch (Exception e) {
                
                if (e.getCause() instanceof SecurityException) {
                    Slog.w(TAG, "SetSplashScreenTheme: SecurityException (wrapped) caught, bypassing: " + e.getCause().getMessage());
                    return null;
                }
                throw e; 
            }
        }
    }

    
    public static class XiaomiSecurityBypass extends MethodHook {
        private static final String[] XIAOMI_SECURITY_METHODS = {
            "setApplicationEnabledSetting",
            "setComponentEnabledSetting", 
            "setInstallLocation",
            "setInstallerPackageName",
            "setPackageStoppedState",
            "setSystemAppState",
            "setApplicationCategoryHint",
            "setApplicationHiddenSettingAsUser",
            "setBlockUninstallForUser",
            "setDefaultBrowserPackageNameAsUser",
            "setDistractingPackageRestrictionsAsUser",
            "setPackagesSuspendedAsUser",
            "setUpdateAvailable",
            "setRequiredForSystemUser",
            "setSystemAppHiddenUntilInstalled",
            "setHarmfulAppWarningEnabled",
            "setKeepUninstalledPackages",
            "verifyIntentFilter",
            "verifyPendingInstall",
            "extendVerificationTimeout",
            "setDefaultHomeActivity",
            "resetApplicationPreferences",
            "clearApplicationProfileData",
            "clearApplicationUserData",
            "deleteApplicationCacheFiles",
            "deleteApplicationCacheFilesAsUser",
            "freeStorageAndNotify",
            "freeStorage",
            "movePackage",
            "movePackageToSd",
            "movePrimaryStorage"
        };

        @Override
        public boolean isEnable() {
            
            return BuildCompat.isMIUI() || 
                   Build.MANUFACTURER.toLowerCase().contains("xiaomi") ||
                   Build.BRAND.toLowerCase().contains("xiaomi") ||
                   Build.DISPLAY.toLowerCase().contains("hyperos");
        }

        @Override
        public String getMethodName() {
            return null; 
        }

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String methodName = method.getName();
            
            
            for (String securityMethod : XIAOMI_SECURITY_METHODS) {
                if (securityMethod.equals(methodName)) {
                    Slog.d(TAG, "XiaomiSecurityBypass: Intercepting " + methodName + " on Xiaomi/HyperOS");
                    
                    
                    if (method.getReturnType() == void.class) {
                        return null;
                    }
                    
                    else if (method.getReturnType() == boolean.class) {
                        return true;
                    }
                    
                    else if (method.getReturnType() == int.class) {
                        return 0;
                    }
                    
                    else {
                        return null;
                    }
                }
            }
            
            
            try {
                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "XiaomiSecurityBypass: SecurityException in " + methodName + ", bypassing: " + e.getMessage());
                
                if (method.getReturnType() == boolean.class) {
                    return false;
                } else if (method.getReturnType() == int.class) {
                    return -1;
                } else {
                    return null;
                }
            } catch (Exception e) {
                if (e.getCause() instanceof SecurityException) {
                    Slog.w(TAG, "XiaomiSecurityBypass: SecurityException (wrapped) in " + methodName + ", bypassing: " + e.getCause().getMessage());
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    } else if (method.getReturnType() == int.class) {
                        return -1;
                    } else {
                        return null;
                    }
                }
                throw e;
            }
        }
    }
}
