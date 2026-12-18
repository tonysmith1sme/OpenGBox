package com.tony.opengbox.core.engine.gms.compat;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.content.pm.VersionedPackage;
import com.tony.opengbox.core.engine.gms.spoof.SigningInfoSpoof;
import com.tony.opengbox.core.engine.gms.spoof.SpoofSignatures;

/**
 * PackageManager response layer inside the container (M5).
 *
 * Resolve installed apps and manifest components inside the caller's container
 * before falling back to the device. Keep the custom routes when regenerating
 * the remaining PackageManager delegation methods.
 */
public final class GuestPackageManager extends PackageManager {

    @Override
    public PackageInfo getPackageInfo(String name, PackageManager.PackageInfoFlags flags) throws PackageManager.NameNotFoundException {
        return getPackageInfo(name, (int) flags.getValue());
    }

    @Override
    public PackageInfo getPackageInfo(VersionedPackage name, PackageManager.PackageInfoFlags flags) throws PackageManager.NameNotFoundException {
        return getPackageInfo(name, (int) flags.getValue());
    }

    @Override
    public ApplicationInfo getApplicationInfo(String name, PackageManager.ApplicationInfoFlags flags) throws PackageManager.NameNotFoundException {
        return getApplicationInfo(name, (int) flags.getValue());
    }
    @Override
    public android.content.pm.ActivityInfo getActivityInfo(android.content.ComponentName name, PackageManager.ComponentInfoFlags flags) throws PackageManager.NameNotFoundException {
        return getActivityInfo(name, (int) flags.getValue());
    }
    @Override
    public android.content.pm.ActivityInfo getReceiverInfo(android.content.ComponentName name, PackageManager.ComponentInfoFlags flags) throws PackageManager.NameNotFoundException {
        return getReceiverInfo(name, (int) flags.getValue());
    }
    @Override
    public android.content.pm.ServiceInfo getServiceInfo(android.content.ComponentName name, PackageManager.ComponentInfoFlags flags) throws PackageManager.NameNotFoundException {
        return getServiceInfo(name, (int) flags.getValue());
    }
    @Override
    public android.content.pm.ProviderInfo getProviderInfo(android.content.ComponentName name, PackageManager.ComponentInfoFlags flags) throws PackageManager.NameNotFoundException {
        return getProviderInfo(name, (int) flags.getValue());
    }
    private final PackageManager base;
    private final GuestArchiveIndex archiveIndex = new GuestArchiveIndex();
    private final GuestResourceIndex resources;
    private final GmsPackageState state;

    /**
     * 本容器实例对外暴露的 uid；-1 表示不伪造。
     *
     * native 侧的 getuid() hook 在 arm 真机上才是完整方案；这里补的是**数据面**：
     * 应用读 {@code getApplicationInfo().uid} / {@code getPackageInfo().applicationInfo.uid}
     * 时也应当看到一个"属于自己"的 uid，而不是宿主的。
     */
    private final int fakeUid;

    public GuestPackageManager(PackageManager base, GmsPackageState state) {
        this(base, state, -1);
    }

    public GuestPackageManager(PackageManager base, GmsPackageState state, int fakeUid) {
        this(base, state, fakeUid, true);
    }

    /** @param spoofSignatures 是否把伪装表里的包签名换成正版证书（见 SpoofSignatures） */
    public GuestPackageManager(PackageManager base, GmsPackageState state, int fakeUid,
                               boolean spoofSignatures) {
        this.base = base;
        this.state = state;
        this.resources = new GuestResourceIndex(state);
        this.fakeUid = fakeUid;
        this.spoofSignatures = spoofSignatures;
    }

    public GuestPackageManager(PackageManager base, GmsPackageState state, int fakeUid,
                               java.io.File componentStateDirectory) {
        this(base, state, fakeUid, true);
        componentStateStore = new ComponentStateStore(componentStateDirectory);
    }

    private ComponentStateStore componentStateStore;

    private <T extends android.content.pm.ComponentInfo> T visibleComponent(T info, int flags)
            throws PackageManager.NameNotFoundException {
        int override = getComponentEnabledSetting(new android.content.ComponentName(info.packageName, info.name));
        if (override != COMPONENT_ENABLED_STATE_DEFAULT) {
            info.enabled = override == COMPONENT_ENABLED_STATE_ENABLED;
        }
        if ((!info.enabled || !info.applicationInfo.enabled)
                && (flags & MATCH_DISABLED_COMPONENTS) == 0
                && !((flags & MATCH_DISABLED_UNTIL_USED_COMPONENTS) != 0
                     && override == COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED)) {
            throw new PackageManager.NameNotFoundException(info.packageName + "/" + info.name);
        }
        return info;
    }
    private final boolean spoofSignatures;
    private boolean spoofLogged = false;

    /**
     * 把 {@link PackageInfo#signatures} 换成正版证书。
     *
     * 签名校验只比对证书字节，不验证「这个 APK 是否真被该证书签过」，
     * 所以替换 DER 就足以让 `getPackageInfo(GET_SIGNATURES)` 的调用方认为
     * 这是 Google（或 microG）签名的包。
     */
    /**
     * 批量结果统一过一遍：签名换成伪装值、uid 换成伪值。
     *
     * 应用一次性拉全部包信息（`getInstalledPackages` 之类）时，如果只处理
     * 单个查询路径，这里就会漏出真实签名。
     */
    private void spoofList(java.util.List list, int flags) {
        if (!spoofSignatures || list == null) return;
        for (Object item : list) {
            try {
                if (item instanceof PackageInfo) {
                    withSpoofedSignatures((PackageInfo) item, flags);
                } else if (item instanceof android.content.pm.ApplicationInfo) {
                    withFakeUid((android.content.pm.ApplicationInfo) item);
                }
            } catch (Throwable ignored) {
                // 单条失败不该影响整批
            }
        }
    }

    /** 每包缓存一个伪造的 SigningInfo，避免每次查询都重新反射构造。 */
    private final java.util.Map<String, Object> signingInfoCache = new java.util.HashMap<>();

    /** `PackageManager.GET_SIGNING_CERTIFICATES`（API 28+）。用字面值避免低版本找不到字段。 */
    private static final int FLAG_SIGNING_CERTIFICATES = 0x08000000;

    private PackageInfo withSpoofedSignatures(PackageInfo info, int flags) {
        if (!spoofSignatures || info == null) return info;
        Signature spoofed = SpoofSignatures.INSTANCE.signatureFor(info.packageName);
        if (spoofed == null) return info;

        info.signatures = new Signature[]{spoofed};

        // API 28+ 还有 signingInfo（GET_SIGNING_CERTIFICATES）。只换 signatures 的话，
        // 同一个应用换一种查询方式就能看出签名是假的。
        //
        // 注意判断的是 **flags 有没有要 signingInfo**，而不是「原对象里有没有」——
        // GMS 三件套的 PackageInfo 是我们自己合成的，signingInfo 本来就是 null，
        // 按后者判断会永远跳过填充。
        boolean wantsSigningInfo = (flags & FLAG_SIGNING_CERTIFICATES) != 0;
        if (android.os.Build.VERSION.SDK_INT >= 28 && wantsSigningInfo) {
            Object fake = signingInfoCache.get(info.packageName);
            if (fake == null) {
                fake = SigningInfoSpoof.INSTANCE.create(new Signature[]{spoofed});
                if (fake != null) {
                    signingInfoCache.put(info.packageName, fake);
                } else {
                    android.util.Log.w("OpenGBoxSpoof",
                            "signingInfo 构造失败：" + SigningInfoSpoof.INSTANCE.getLastNote());
                }
            }
            if (fake instanceof android.content.pm.SigningInfo) {
                info.signingInfo = (android.content.pm.SigningInfo) fake;
            }
        }

        if (!spoofLogged) {
            spoofLogged = true;
            android.util.Log.i("OpenGBoxSpoof",
                    "签名伪装生效：" + info.packageName + " → "
                            + SpoofSignatures.INSTANCE.spoofedPackages().size() + " 个包在伪装表内"
                            + (SigningInfoSpoof.INSTANCE.isUsable() ? "（含 signingInfo）" : "（signingInfo 不可用）"));
        }
        return info;
    }

    /** 把结果里的 uid 换成伪值（-1 时原样返回）。 */
    private ApplicationInfo withFakeUid(ApplicationInfo info) {
        if (info != null && fakeUid >= 0) {
            info.uid = fakeUid;
        }
        return info;
    }

    private PackageInfo withFakeUid(PackageInfo info) {
        if (info != null && fakeUid >= 0) {
            if (info.applicationInfo != null) {
                info.applicationInfo.uid = fakeUid;
            }
        }
        return info;
    }

    @Override
    public void addPackageToPreferred(java.lang.String p0) {
        base.addPackageToPreferred(p0);
    }

    @Override
    public boolean addPermission(android.content.pm.PermissionInfo p0) {
        return base.addPermission(p0);
    }

    @Override
    public boolean addPermissionAsync(android.content.pm.PermissionInfo p0) {
        return base.addPermissionAsync(p0);
    }

    @Override
    public void addPreferredActivity(android.content.IntentFilter p0, int p1, android.content.ComponentName[] p2, android.content.ComponentName p3) {
        base.addPreferredActivity(p0, p1, p2, p3);
    }

    @Override
    public boolean canRequestPackageInstalls() {
        return base.canRequestPackageInstalls();
    }

    @Override
    public java.lang.String[] canonicalToCurrentPackageNames(java.lang.String[] p0) {
        return base.canonicalToCurrentPackageNames(p0);
    }

    @Override
    public int checkPermission(java.lang.String p0, java.lang.String p1) {
        return base.checkPermission(p0, p1);
    }

    @Override
    public int checkSignatures(int p0, int p1) {
        // 同一个伪 uid 一定「同签名」；否则交给宿主判断
        if (spoofSignatures && p0 == p1) return PackageManager.SIGNATURE_MATCH;
        return runCatchingInt(p0, p1);
    }

    @Override
    public int checkSignatures(java.lang.String p0, java.lang.String p1) {
        // 两个包都伪装成同一张证书（例如 GMS 与 Play Store）→ 视为同签名
        if (spoofSignatures && SpoofSignatures.INSTANCE.sameIdentity(p0, p1)) {
            return PackageManager.SIGNATURE_MATCH;
        }
        try {
            return base.checkSignatures(p0, p1);
        } catch (Throwable t) {
            // guest 包在宿主里并不存在，问宿主要签名只会抛异常
            return PackageManager.SIGNATURE_UNKNOWN_PACKAGE;
        }
    }

    private int runCatchingInt(int p0, int p1) {
        try {
            return base.checkSignatures(p0, p1);
        } catch (Throwable t) {
            return PackageManager.SIGNATURE_UNKNOWN_PACKAGE;
        }
    }

    @Override
    public void clearInstantAppCookie() {
        base.clearInstantAppCookie();
    }

    @Override
    public void clearPackagePreferredActivities(java.lang.String p0) {
        base.clearPackagePreferredActivities(p0);
    }

    @Override
    public java.lang.String[] currentToCanonicalPackageNames(java.lang.String[] p0) {
        return base.currentToCanonicalPackageNames(p0);
    }

    @Override
    public void extendVerificationTimeout(int p0, int p1, long p2) {
        base.extendVerificationTimeout(p0, p1, p2);
    }

    @Override
    public android.graphics.drawable.Drawable getActivityBanner(android.content.ComponentName p0) throws android.content.pm.PackageManager.NameNotFoundException {
        android.content.pm.ActivityInfo page = state.installed(p0.getPackageName()) == null ? null : getActivityInfo(p0, 0);
        return page != null ? page.loadBanner(this) : base.getActivityBanner(p0);
    }

    @Override
    public android.graphics.drawable.Drawable getActivityBanner(android.content.Intent p0) throws android.content.pm.PackageManager.NameNotFoundException {
        android.content.pm.ActivityInfo page = guestActivity(p0);
        return page != null ? page.loadBanner(this) : base.getActivityBanner(p0);
    }

    @Override
    public android.graphics.drawable.Drawable getActivityIcon(android.content.ComponentName p0) throws android.content.pm.PackageManager.NameNotFoundException {
        android.content.pm.ActivityInfo page = state.installed(p0.getPackageName()) == null ? null : getActivityInfo(p0, 0);
        return page != null ? page.loadIcon(this) : base.getActivityIcon(p0);
    }

    @Override
    public android.graphics.drawable.Drawable getActivityIcon(android.content.Intent p0) throws android.content.pm.PackageManager.NameNotFoundException {
        android.content.pm.ActivityInfo page = guestActivity(p0);
        return page != null ? page.loadIcon(this) : base.getActivityIcon(p0);
    }

    @Override
    public android.content.pm.ActivityInfo getActivityInfo(android.content.ComponentName p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        com.tony.opengbox.core.engine.model.InstalledApp app = state.installed(p0.getPackageName());
        if (app != null) {
            android.content.pm.ActivityInfo info = (android.content.pm.ActivityInfo) archiveIndex.component(
                base, app, p0.getClassName(), p1, PackageManager.GET_ACTIVITIES);
            info.applicationInfo = getApplicationInfo(app.getPackageName(), p1);
            return visibleComponent(info, p1);
        }
        return base.getActivityInfo(p0, p1);
    }

    @Override
    public android.graphics.drawable.Drawable getActivityLogo(android.content.ComponentName p0) throws android.content.pm.PackageManager.NameNotFoundException {
        android.content.pm.ActivityInfo page = state.installed(p0.getPackageName()) == null ? null : getActivityInfo(p0, 0);
        return page != null ? page.loadLogo(this) : base.getActivityLogo(p0);
    }

    @Override
    public android.graphics.drawable.Drawable getActivityLogo(android.content.Intent p0) throws android.content.pm.PackageManager.NameNotFoundException {
        android.content.pm.ActivityInfo page = guestActivity(p0);
        return page != null ? page.loadLogo(this) : base.getActivityLogo(p0);
    }

    @Override
    public java.util.List getAllPermissionGroups(int p0) {
        return base.getAllPermissionGroups(p0);
    }

    @Override
    public android.graphics.drawable.Drawable getApplicationBanner(android.content.pm.ApplicationInfo p0) {
        if (state.installed(p0.packageName) != null) return p0.loadBanner(this);
        return base.getApplicationBanner(p0);
    }

    @Override
    public android.graphics.drawable.Drawable getApplicationBanner(java.lang.String p0) throws android.content.pm.PackageManager.NameNotFoundException {
        if (state.installed(p0) != null) return getApplicationInfo(p0, 0).loadBanner(this);
        return base.getApplicationBanner(p0);
    }

    @Override
    public int getApplicationEnabledSetting(java.lang.String p0) {
        // 这个 PM 只服务 guest：组件启用状态一律按默认应答。
        // 直接问系统会抛 RemoteException（guest 包未安装），实测会中断 guest onCreate。
        return android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    @Override
    public android.graphics.drawable.Drawable getApplicationIcon(android.content.pm.ApplicationInfo p0) {
        if (state.installed(p0.packageName) != null) return p0.loadIcon(this);
        return base.getApplicationIcon(p0);
    }

    @Override
    public android.graphics.drawable.Drawable getApplicationIcon(java.lang.String p0) throws android.content.pm.PackageManager.NameNotFoundException {
        if (state.installed(p0) != null) return getApplicationInfo(p0, 0).loadIcon(this);
        return base.getApplicationIcon(p0);
    }

    @Override
    public android.content.pm.ApplicationInfo getApplicationInfo(java.lang.String p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        com.tony.opengbox.core.engine.model.InstalledApp app = state.installed(p0);
        if (app != null) return withFakeUid(archiveIndex.application(base, state, app, p1));
        return withFakeUid(GmsResolver.getApplicationInfo(base, state, p0, p1));
    }

    @Override
    public java.lang.CharSequence getApplicationLabel(android.content.pm.ApplicationInfo p0) {
        if (state.installed(p0.packageName) != null) return p0.loadLabel(this);
        return base.getApplicationLabel(p0);
    }

    @Override
    public android.graphics.drawable.Drawable getApplicationLogo(android.content.pm.ApplicationInfo p0) {
        if (state.installed(p0.packageName) != null) return p0.loadLogo(this);
        return base.getApplicationLogo(p0);
    }

    @Override
    public android.graphics.drawable.Drawable getApplicationLogo(java.lang.String p0) throws android.content.pm.PackageManager.NameNotFoundException {
        if (state.installed(p0) != null) return getApplicationInfo(p0, 0).loadLogo(this);
        return base.getApplicationLogo(p0);
    }

    @Override
    public android.content.pm.ChangedPackages getChangedPackages(int p0) {
        return base.getChangedPackages(p0);
    }

    /** 组件启用状态覆盖表：key = "包名/类名"。语义等同系统的 PackageManagerService 内存态。 */
    private final java.util.Map<java.lang.String, java.lang.Integer> COMPONENT_STATE =
            new java.util.concurrent.ConcurrentHashMap<java.lang.String, java.lang.Integer>();

    private static java.lang.String stateKey(android.content.ComponentName c) {
        return c.getPackageName() + "/" + c.getClassName();
    }

    @Override
    public int getComponentEnabledSetting(android.content.ComponentName p0) {
        // 语义必须和系统一致：从没被 set 过就是 DEFAULT（按 manifest 声明），
        // 不能恒返回 ENABLED —— Vending 的 MainActivity 正是用
        // `state == ENABLED` 判断"工作资料商店是否启用"，恒 ENABLED 会让它
        // 进 WorkAppsActivity，而 WorkAppsActivity 发现没有 work 账号又跳回
        // MainActivity，形成两个 Activity 互跳的死循环。
        if (p0 == null) {
            return android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
        }
        if (componentStateStore != null) return componentStateStore.get(stateKey(p0));
        java.lang.Integer v = COMPONENT_STATE.get(stateKey(p0));
        return v == null
                ? android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                : v.intValue();
    }

    @Override
    public android.graphics.drawable.Drawable getDefaultActivityIcon() {
        return base.getDefaultActivityIcon();
    }

    @Override
    public android.graphics.drawable.Drawable getDrawable(java.lang.String p0, int p1, android.content.pm.ApplicationInfo p2) {
        if (state.installed(p0) == null) return base.getDrawable(p0, p1, p2);
        if (p1 == 0) return null;
        try {
            return guestResourcesOf(p0).getDrawable(p1, null);
        } catch (NameNotFoundException | android.content.res.Resources.NotFoundException ignored) {
            return null;
        }
    }

    @Override
    public java.util.List getInstalledApplications(int p0) {
        java.util.List list = GmsResolver.getInstalledApplications(base, state, p0);
        spoofList(list, p0);
        return list;
    }

    @Override
    public java.util.List getInstalledPackages(int p0) {
        java.util.List list = GmsResolver.getInstalledPackages(base, state, p0);
        spoofList(list, p0);
        return list;
    }

    @Override
    public java.lang.String getInstallerPackageName(java.lang.String p0) {
        // 转发给宿主 PMS 会抛 IllegalArgumentException: Unknown package: com.android.vending
        // （容器里的包在系统看来根本不存在）。Play Store 的 Cronet 初始化调它，
        // 异常直接让 :gN 进程 FATAL → 商店首页永远转圈。
        // 容器内的包一律按"来自 Google Play"回答，与 getInstallSourceInfo 的口径一致。
        if (p0 == null) return null;
        if ("com.android.vending".equals(p0)) return null;   // 商店自己：系统预装语义
        return "com.android.vending";
    }

    @Override
    public byte[] getInstantAppCookie() {
        return base.getInstantAppCookie();
    }

    @Override
    public int getInstantAppCookieMaxBytes() {
        return base.getInstantAppCookieMaxBytes();
    }

    @Override
    public android.content.pm.InstrumentationInfo getInstrumentationInfo(android.content.ComponentName p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return base.getInstrumentationInfo(p0, p1);
    }

    private Intent guestLaunch(String pkg, String category) {
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(pkg);
        ResolveInfo entry = resolveActivity(main, 0);
        if (entry == null) return null;
        return main.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .setClassName(pkg, entry.activityInfo.name);
    }

    @Override
    public Intent getLaunchIntentForPackage(String pkg) {
        if (state.installed(pkg) == null) return base.getLaunchIntentForPackage(pkg);
        Intent info = guestLaunch(pkg, Intent.CATEGORY_INFO);
        return info != null ? info : guestLaunch(pkg, Intent.CATEGORY_LAUNCHER);
    }

    @Override
    public Intent getLeanbackLaunchIntentForPackage(String pkg) {
        return state.installed(pkg) == null ? base.getLeanbackLaunchIntentForPackage(pkg)
            : guestLaunch(pkg, Intent.CATEGORY_LEANBACK_LAUNCHER);
    }

    private android.content.Context callerContext;

    public void attachCaller(com.tony.opengbox.core.engine.context.GuestContext context) {
        if (context.getPackageName().equals(state.getCallerPackage()) && callerContext == null) {
            callerContext = context;
        }
    }

    @Override
    @androidx.annotation.RequiresApi(33)
    public android.content.IntentSender getLaunchIntentSenderForPackage(String pkg) {
        if (state.installed(pkg) == null) return base.getLaunchIntentSenderForPackage(pkg);
        if (callerContext == null) throw new IllegalStateException("No guest context for launch");
        Intent launch = getLaunchIntentForPackage(pkg);
        // Like the framework, fail at send time for an installed package
        // without a launchable component. Never launch its device counterpart.
        Intent target = launch != null ? launch : new Intent(Intent.ACTION_MAIN)
            .setPackage(pkg).setIdentifier(java.util.UUID.randomUUID().toString());
        android.app.PendingIntent token = android.app.PendingIntent.getActivity(
            callerContext, 0, target, android.app.PendingIntent.FLAG_IMMUTABLE);
        if (launch == null) token.cancel();
        return token.getIntentSender();
    }

    @Override
    public java.lang.String getNameForUid(int p0) {
        return base.getNameForUid(p0);
    }

    @Override
    public int[] getPackageGids(java.lang.String p0) throws android.content.pm.PackageManager.NameNotFoundException {
        return base.getPackageGids(p0);
    }

    @Override
    public int[] getPackageGids(java.lang.String p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return base.getPackageGids(p0, p1);
    }

    @Override
    public android.content.pm.PackageInfo getPackageInfo(android.content.pm.VersionedPackage p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return withSpoofedSignatures(GmsResolver.getPackageInfo(base, state, p0, p1), p1);
    }

    /**
     * 从 APK 归档读包信息。
     *
     * 这个方法是 public 非 abstract，原来的委托块里没有它；但 microG 自检的
     * `firstSignatureDigest(context, pkg, archive = true)` 走的正是它 ——
     * 不覆盖的话，从「已安装包」读到的是伪签名、从「APK 文件」读到的是真签名，
     * 两处不一致会直接被判定为篡改。
     */
    @Override
    public PackageInfo getPackageArchiveInfo(String archiveFilePath, int flags) {
        PackageInfo info = base.getPackageArchiveInfo(archiveFilePath, flags);
        return withSpoofedSignatures(info, flags);
    }

    @Override
    public android.content.pm.PackageInfo getPackageInfo(java.lang.String p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return withSpoofedSignatures(withFakeUid(GmsResolver.getPackageInfo(base, state, p0, p1)), p1);
    }

    @Override
    public android.content.pm.PackageInstaller getPackageInstaller() {
        com.tony.opengbox.core.engine.model.InstalledApp caller = state.getCallerPackage() == null
            ? null : state.installed(state.getCallerPackage());
        return caller == null
            ? com.tony.opengbox.core.installer.IsolatedPackageInstaller.create(base.getPackageInstaller())
            : com.tony.opengbox.core.installer.IsolatedPackageInstaller.create(
                base.getPackageInstaller(), caller.getPackageName(), caller.getUserId(), caller.getInstanceId());
    }

    @Override
    public int getPackageUid(java.lang.String p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return GmsResolver.getPackageUid(base, state, p0, p1);
    }

    @Override
    public java.lang.String[] getPackagesForUid(int p0) {
        return GmsResolver.getPackagesForUid(base, state, p0);
    }

    @Override
    public java.util.List getPackagesHoldingPermissions(java.lang.String[] p0, int p1) {
        java.util.List list;
        try {
            list = base.getPackagesHoldingPermissions(p0, p1);
        } catch (Throwable t) {
            return new java.util.ArrayList();
        }
        spoofList(list, p1);
        return list;
    }

    @Override
    public android.content.pm.PermissionGroupInfo getPermissionGroupInfo(java.lang.String p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return base.getPermissionGroupInfo(p0, p1);
    }

    @Override
    public android.content.pm.PermissionInfo getPermissionInfo(java.lang.String p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return base.getPermissionInfo(p0, p1);
    }

    @Override
    public int getPreferredActivities(java.util.List p0, java.util.List p1, java.lang.String p2) {
        return base.getPreferredActivities(p0, p1, p2);
    }

    @Override
    public java.util.List getPreferredPackages(int p0) {
        java.util.List list;
        try {
            list = base.getPreferredPackages(p0);
        } catch (Throwable t) {
            return new java.util.ArrayList();
        }
        spoofList(list, p0);
        return list;
    }

    @Override
    public android.content.pm.ProviderInfo getProviderInfo(android.content.ComponentName p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        com.tony.opengbox.core.engine.model.InstalledApp app = state.installed(p0.getPackageName());
        if (app != null) {
            android.content.pm.ProviderInfo info = (android.content.pm.ProviderInfo) archiveIndex.component(
                base, app, p0.getClassName(), p1, PackageManager.GET_PROVIDERS);
            info.applicationInfo = getApplicationInfo(app.getPackageName(), p1);
            return visibleComponent(info, p1);
        }
        return base.getProviderInfo(p0, p1);
    }

    @Override
    public android.content.pm.ActivityInfo getReceiverInfo(android.content.ComponentName p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        com.tony.opengbox.core.engine.model.InstalledApp app = state.installed(p0.getPackageName());
        if (app != null) {
            android.content.pm.ActivityInfo info = (android.content.pm.ActivityInfo) archiveIndex.component(
                base, app, p0.getClassName(), p1, PackageManager.GET_RECEIVERS);
            info.applicationInfo = getApplicationInfo(app.getPackageName(), p1);
            return visibleComponent(info, p1);
        }
        return base.getReceiverInfo(p0, p1);
    }

    @Override
    public android.content.res.Resources getResourcesForActivity(android.content.ComponentName p0) throws android.content.pm.PackageManager.NameNotFoundException {
        if (state.installed(p0.getPackageName()) != null) {
            getActivityInfo(p0, 0);
            return guestResourcesOf(p0.getPackageName());
        }
        return base.getResourcesForActivity(p0);
    }

    @Override
    public android.content.res.Resources getResourcesForApplication(android.content.pm.ApplicationInfo p0)
            throws android.content.pm.PackageManager.NameNotFoundException {
        return state.installed(p0.packageName) == null ? base.getResourcesForApplication(p0) : guestResourcesOf(p0.packageName);
    }

    @Override
    public android.content.res.Resources getResourcesForApplication(java.lang.String p0)
            throws android.content.pm.PackageManager.NameNotFoundException {
        return state.installed(p0) == null ? base.getResourcesForApplication(p0) : guestResourcesOf(p0);
    }

    /**
     * Use the registered APK set, not a caller's mutable sourceDir. Component
     * and application resource IDs occupy the owner's namespace, even when a
     * different build of that package is also installed on the device.
     */
    private android.content.res.Resources guestResourcesOf(String pkg)
            throws PackageManager.NameNotFoundException {
        com.tony.opengbox.core.engine.model.InstalledApp app = state.installed(pkg);
        if (app == null) throw new PackageManager.NameNotFoundException(pkg);
        return resources.resources(app);
    }

    private android.content.pm.ActivityInfo guestActivity(Intent intent) throws NameNotFoundException {
        if (intent.getComponent() != null) {
            return state.installed(intent.getComponent().getPackageName()) != null
                    ? getActivityInfo(intent.getComponent(), 0) : null;
        }
        ResolveInfo match = resolveActivity(intent, MATCH_DEFAULT_ONLY);
        if (match != null && match.activityInfo != null && state.installed(match.activityInfo.packageName) != null) {
            return match.activityInfo;
        }
        if (intent.getPackage() != null && state.installed(intent.getPackage()) != null) {
            throw new NameNotFoundException(intent.getPackage());
        }
        return null;
    }

    // Android's PackageItemInfo.loadIcon calls these virtual methods. Some
    // public SDK stubs omit their declarations, so do not use @Override.
    public android.graphics.drawable.Drawable loadItemIcon(android.content.pm.PackageItemInfo item, ApplicationInfo app) {
        if (state.installed(item.packageName) == null) return item.loadIcon(base);
        return loadGuestIcon(item, app);
    }

    public android.graphics.drawable.Drawable loadUnbadgedItemIcon(android.content.pm.PackageItemInfo item, ApplicationInfo app) {
        if (state.installed(item.packageName) == null) return item.loadUnbadgedIcon(base);
        return loadGuestIcon(item, app);
    }

    private android.graphics.drawable.Drawable loadGuestIcon(android.content.pm.PackageItemInfo item, ApplicationInfo app) {
        int id = item.icon != 0 ? item.icon : (app != null ? app.icon : 0);
        android.graphics.drawable.Drawable icon = getDrawable(item.packageName, id, app);
        if (icon == null && app != null && app.icon != id) icon = getDrawable(item.packageName, app.icon, app);
        return icon != null ? icon : base.getDefaultActivityIcon();
    }

    @Override
    public android.content.pm.ServiceInfo getServiceInfo(android.content.ComponentName p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        com.tony.opengbox.core.engine.model.InstalledApp app = state.installed(p0.getPackageName());
        if (app != null) {
            android.content.pm.ServiceInfo info = (android.content.pm.ServiceInfo) archiveIndex.component(
                base, app, p0.getClassName(), p1, PackageManager.GET_SERVICES);
            info.applicationInfo = getApplicationInfo(app.getPackageName(), p1);
            return visibleComponent(info, p1);
        }
        return base.getServiceInfo(p0, p1);
    }

    @Override
    public java.util.List getSharedLibraries(int p0) {
        return base.getSharedLibraries(p0 & ~0x00400000);
    }

    @Override
    public android.content.pm.FeatureInfo[] getSystemAvailableFeatures() {
        return base.getSystemAvailableFeatures();
    }

    @Override
    public java.lang.String[] getSystemSharedLibraryNames() {
        return base.getSystemSharedLibraryNames();
    }

    @Override
    public java.lang.CharSequence getText(java.lang.String p0, int p1, android.content.pm.ApplicationInfo p2) {
        if (state.installed(p0) == null) return base.getText(p0, p1, p2);
        if (p1 == 0) return null;
        try {
            return guestResourcesOf(p0).getText(p1);
        } catch (NameNotFoundException | android.content.res.Resources.NotFoundException ignored) {
            return null;
        }
    }

    @Override
    public android.graphics.drawable.Drawable getUserBadgedDrawableForDensity(android.graphics.drawable.Drawable p0, android.os.UserHandle p1, android.graphics.Rect p2, int p3) {
        return base.getUserBadgedDrawableForDensity(p0, p1, p2, p3);
    }

    @Override
    public android.graphics.drawable.Drawable getUserBadgedIcon(android.graphics.drawable.Drawable p0, android.os.UserHandle p1) {
        return base.getUserBadgedIcon(p0, p1);
    }

    @Override
    public java.lang.CharSequence getUserBadgedLabel(java.lang.CharSequence p0, android.os.UserHandle p1) {
        return base.getUserBadgedLabel(p0, p1);
    }

    @Override
    public android.content.res.XmlResourceParser getXml(java.lang.String p0, int p1, android.content.pm.ApplicationInfo p2) {
        if (state.installed(p0) == null) return base.getXml(p0, p1, p2);
        if (p1 == 0) return null;
        try {
            return guestResourcesOf(p0).getXml(p1);
        } catch (NameNotFoundException | android.content.res.Resources.NotFoundException ignored) {
            return null;
        }
    }

    @Override
    public boolean hasSystemFeature(java.lang.String p0) {
        return base.hasSystemFeature(p0);
    }

    @Override
    public boolean hasSystemFeature(java.lang.String p0, int p1) {
        return base.hasSystemFeature(p0, p1);
    }

    @Override
    public boolean isInstantApp() {
        return base.isInstantApp();
    }

    @Override
    public boolean isInstantApp(java.lang.String p0) {
        return base.isInstantApp(p0);
    }

    @Override
    public boolean isPermissionRevokedByPolicy(java.lang.String p0, java.lang.String p1) {
        return base.isPermissionRevokedByPolicy(p0, p1);
    }

    @Override
    public boolean isSafeMode() {
        return base.isSafeMode();
    }

    @Override
    public java.util.List<ResolveInfo> queryBroadcastReceivers(android.content.Intent p0, int p1) {
        java.util.List<android.content.pm.ResolveInfo> found = GuestIntentCandidates.query(
                this, base, state, p0, p1, GuestManifestQuery.Kind.RECEIVER, false);
        if (found != null) return found;
        return base.queryBroadcastReceivers(p0, p1);
    }

    @Override
    public java.util.List<ResolveInfo> queryBroadcastReceivers(android.content.Intent intent, PackageManager.ResolveInfoFlags flags) {
        return queryBroadcastReceivers(intent, (int) flags.getValue());
    }

    @Override
    public java.util.List<android.content.pm.ProviderInfo> queryContentProviders(String p0, int p1, int p2) {
        return GuestProviderQuery.byProcess(this, base, state, p0, p1, p2);
    }

    @Override
    public java.util.List<android.content.pm.ProviderInfo> queryContentProviders(String process, int uid, PackageManager.ComponentInfoFlags flags) {
        return queryContentProviders(process, uid, (int) flags.getValue());
    }

    @Override
    public java.util.List queryInstrumentation(java.lang.String p0, int p1) {
        return base.queryInstrumentation(p0, p1);
    }

    public android.content.ComponentName uniqueLocalActivity(android.content.Intent intent) {
        return GuestIntentCandidates.INSTANCE.uniqueLocalActivity(this, base, state, intent);
    }

    @Override
    public java.util.List<ResolveInfo> queryIntentActivities(android.content.Intent p0, int p1) {
        java.util.List<android.content.pm.ResolveInfo> found = GuestIntentCandidates.query(
                this, base, state, p0, p1, GuestManifestQuery.Kind.ACTIVITY, false);
        if (found != null) return found;
        return base.queryIntentActivities(p0, p1);
    }

    @Override
    public java.util.List<ResolveInfo> queryIntentActivities(android.content.Intent intent, PackageManager.ResolveInfoFlags flags) {
        return queryIntentActivities(intent, (int) flags.getValue());
    }

    @Override
    public java.util.List queryIntentActivityOptions(android.content.ComponentName p0, android.content.Intent[] p1, android.content.Intent p2, int p3) {
        return base.queryIntentActivityOptions(p0, p1, p2, p3);
    }

    @Override
    public java.util.List<ResolveInfo> queryIntentContentProviders(android.content.Intent p0, int p1) {
        java.util.List<ResolveInfo> found = GuestIntentCandidates.query(
                this, base, state, p0, p1, GuestManifestQuery.Kind.PROVIDER, false);
        return found != null ? found : base.queryIntentContentProviders(p0, p1);
    }

    @Override
    public java.util.List<ResolveInfo> queryIntentContentProviders(android.content.Intent intent, PackageManager.ResolveInfoFlags flags) {
        return queryIntentContentProviders(intent, (int) flags.getValue());
    }

    @Override
    public java.util.List<ResolveInfo> queryIntentServices(android.content.Intent p0, int p1) {
        java.util.List<android.content.pm.ResolveInfo> found = GuestIntentCandidates.query(
                this, base, state, p0, p1, GuestManifestQuery.Kind.SERVICE, false);
        if (found != null && (!found.isEmpty() || p0.getComponent() != null ||
                !"com.google.android.gms".equals(p0.getPackage()))) return found;
        return GmsResolver.queryIntentServices(base, state, p0, p1);
    }

    @Override
    public java.util.List<ResolveInfo> queryIntentServices(android.content.Intent intent, PackageManager.ResolveInfoFlags flags) {
        return queryIntentServices(intent, (int) flags.getValue());
    }

    @Override
    public java.util.List queryPermissionsByGroup(java.lang.String p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return base.queryPermissionsByGroup(p0, p1);
    }

    @Override
    public void removePackageFromPreferred(java.lang.String p0) {
        base.removePackageFromPreferred(p0);
    }

    @Override
    public void removePermission(java.lang.String p0) {
        base.removePermission(p0);
    }

    @Override
    public android.content.pm.ResolveInfo resolveActivity(android.content.Intent p0, int p1) {
        java.util.List<android.content.pm.ResolveInfo> found = GuestIntentCandidates.query(
                this, base, state, p0, p1, GuestManifestQuery.Kind.ACTIVITY, true);
        if (found != null) return found.isEmpty() ? null : found.get(0);
        return base.resolveActivity(p0, p1);
    }

    @Override
    public android.content.pm.ResolveInfo resolveActivity(android.content.Intent intent, PackageManager.ResolveInfoFlags flags) {
        return resolveActivity(intent, (int) flags.getValue());
    }

    @Override
    /**
     * APEX/模块信息。系统 PackageManager 的默认实现直接抛
     * {@code UnsupportedOperationException: getInstalledModules not implemented in subclass}，
     * Play Store 启动时会调它（实测 FATAL：AsyncTask 里崩），容器里没有模块概念，返回空表。
     */
    public java.util.List<android.content.pm.ModuleInfo> getInstalledModules(int flags) {
        return java.util.Collections.emptyList();
    }

    /**
     * 安装来源信息。系统 PackageManager 的默认实现直接抛
     * {@code UnsupportedOperationException: getInstallSourceInfo not implemented}
     * （Play Store 启动时调它 → AsyncTask FATAL）。容器里 guest 不是系统安装的，
     * 拿宿主 PMS 也查不到，返回 null 让调用方走"未知来源"分支。
     */
    public android.content.pm.InstallSourceInfo getInstallSourceInfo(java.lang.String packageName) {
        try {
            return base.getInstallSourceInfo(packageName);
        } catch (Throwable ignored) {
            // 容器里的 guest 不是系统装的，宿主也查不到 —— 但调用方会直接解引用返回值
            // （实测 Play Store: NPE Attempt to invoke 'getClass()' on a null object reference），
            // 所以构造一个"来源未知"的 InstallSourceInfo 给它。
            return unknownInstallSource(packageName);
        }
    }

    /** 反射 + Parcel 组装 InstallSourceInfo（构造器是隐藏的，走 CREATOR 最稳）。 */
    private static android.content.pm.InstallSourceInfo unknownInstallSource(String packageName) {
        android.os.Parcel parcel = android.os.Parcel.obtain();
        try {
            parcel.writeString(null);            // initiatingPackageName
            parcel.writeParcelable(null, 0);     // initiatingSigningInfo
            parcel.writeString(null);            // originatingPackageName
            parcel.writeParcelable(null, 0);     // originatingSigningInfo
            parcel.writeString(packageName);     // packageName
            parcel.writeString(null);            // updateOwnerPackageName
            parcel.writeInt(0);                  // packageSource
            parcel.setDataPosition(0);
            return android.content.pm.InstallSourceInfo.CREATOR.createFromParcel(parcel);
        } catch (Throwable t) {
            return null;
        } finally {
            parcel.recycle();
        }
    }

    public android.content.pm.ProviderInfo resolveContentProvider(java.lang.String authority, int flags) {
        if (authority == null || authority.isEmpty()) return null;
        final android.content.pm.ProviderInfo declared =
                com.tony.opengbox.core.engine.server.virtualservice.ContainerProviderIndex.INSTANCE
                        .declared(base, state.getVisibleApps(), authority);
        if (declared != null) {
            try {
                android.content.pm.ProviderInfo info = getProviderInfo(
                        new android.content.ComponentName(declared.packageName, declared.name), flags);
                return info.exported || info.packageName.equals(state.getCallerPackage()) ? info : null;
            } catch (PackageManager.NameNotFoundException ignored) {
                return null;
            }
        }
        final android.content.pm.ProviderInfo runtime =
                com.tony.opengbox.core.engine.server.virtualservice.GuestProviderRegistry.INSTANCE.infoOf(authority);
        if (runtime != null && state.installed(runtime.packageName) == null) return runtime;
        if (GoogleProviderScope.isGuestOnly(authority, state)) return null;
        android.content.pm.ProviderInfo system = base.resolveContentProvider(authority, flags);
        // A second system installation must not resurrect a removed guest split.
        return system != null && state.installed(system.packageName) != null ? null : system;
    }

    @Override
    public android.content.pm.ProviderInfo resolveContentProvider(java.lang.String authority,
            PackageManager.ComponentInfoFlags flags) {
        return resolveContentProvider(authority, (int) flags.getValue());
    }

    @Override
    public android.content.pm.ResolveInfo resolveService(android.content.Intent p0, int p1) {
        java.util.List<android.content.pm.ResolveInfo> found = GuestIntentCandidates.query(
                this, base, state, p0, p1, GuestManifestQuery.Kind.SERVICE, true);
        if (found != null && (!found.isEmpty() || p0.getComponent() != null ||
                !"com.google.android.gms".equals(p0.getPackage()))) {
            return found.isEmpty() ? null : found.get(0);
        }
        return GmsResolver.resolveService(base, state, p0, p1);
    }

    @Override
    public android.content.pm.ResolveInfo resolveService(android.content.Intent intent, PackageManager.ResolveInfoFlags flags) {
        return resolveService(intent, (int) flags.getValue());
    }

    @Override
    public void setApplicationCategoryHint(java.lang.String p0, int p1) {
        base.setApplicationCategoryHint(p0, p1);
    }

    @Override
    public void setApplicationEnabledSetting(java.lang.String p0, int p1, int p2) {
        // guest 包未安装，转发给系统必抛 RemoteException（实测中断 guest onCreate），直接吞掉
        return;    }

    @Override
    public void setComponentEnabledSetting(android.content.ComponentName p0, int p1, int p2) {
        // guest 包未安装，转发给系统必抛 RemoteException（实测中断 guest onCreate），
        // 因此只记在容器自己的覆盖表里，让后续 getComponentEnabledSetting 读得到。
        if (p0 != null) {
            if (p1 < COMPONENT_ENABLED_STATE_DEFAULT || p1 > COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED) {
                throw new IllegalArgumentException("Invalid component enabled state: " + p1);
            }
            if (componentStateStore != null) componentStateStore.set(stateKey(p0), p1);
            else if (p1 == COMPONENT_ENABLED_STATE_DEFAULT) COMPONENT_STATE.remove(stateKey(p0));
            else COMPONENT_STATE.put(stateKey(p0), java.lang.Integer.valueOf(p1));
        }
    }

    @Override
    public void setInstallerPackageName(java.lang.String p0, java.lang.String p1) {
        base.setInstallerPackageName(p0, p1);
    }

    @Override
    public void updateInstantAppCookie(byte[] p0) {
        base.updateInstantAppCookie(p0);
    }

    @Override
    public void verifyPendingInstall(int p0, int p1) {
        base.verifyPendingInstall(p0, p1);
    }

}
