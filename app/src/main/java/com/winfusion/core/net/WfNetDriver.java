package com.winfusion.core.net;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * 把 Android 侧的网络配置写进 {@code net.shm}，供容器里的 nsiproxy 读取。
 *
 * <p>为什么只有这条通道：Android 不给用户态读 {@code /proc/net}，容器里的 IPv6 地址、
 * 路由表、DNS 服务器三样没有任何本地读法。其余字段（IPv4/MTU/MAC/计数器/速率）
 * 容器自己能用 ioctl 与 sysfs 读，而且读得更准，所以这里置位的只有
 * {@link WfNetShm#V_IPV6}、{@link WfNetShm#V_DNS}（容器里没有替代读法），以及
 * {@link WfNetShm#V_ALIAS}、{@link WfNetShm#V_DESCR}、{@link WfNetShm#V_MAC}
 * （容器采得到、但采出来的是 wlan0 那种一眼假的）。
 *
 * <p>生命周期跟着 Launcher 走：{@link #start} 在启动 wine 之前调用，
 * {@link #close} 在容器退出时调用。不 start 也安全 —— 容器侧映射打不开就用本地采法。
 *
 * <p>地址会变（换 WiFi、切蜂窝、开 VPN、漫游），所以这里注册
 * {@link ConnectivityManager.NetworkCallback} 持续刷新。<b>同一块网卡换了地址</b>
 * 与「多了一张网卡」在容器侧是两回事，别在这里合并。
 */
public final class WfNetDriver implements AutoCloseable {

    private static final String TAG = "WfNetDriver";

    /** 映射在 wine 前缀里的位置；容器里看到的是 {@code C:\winfusion\net.shm}。 */
    public static final String SHM_DIR_IN_PREFIX = "drive_c/winfusion";

    public static final String SHM_FILE_NAME = "net.shm";

    /**
     * 关联过程中会连发好几次回调（先无地址、再有 v4、再有 v6 SLAAC），
     * 合并到一次发布，免得程序被反复通知、反复重连。
     */
    private static final long DEBOUNCE_MS = 500L;

    private final Path shmPath;
    /** 呈现给 Windows 的网卡身份；null = 关闭伪装，容器按真实接口名呈现。 */
    @Nullable
    private final WfNicIdentity identity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable publishTask = this::publishNow;

    /* 当前还在线的 Network 集合。getAllNetworks() 在 API 31 起标了弃用（要求改成靠回调维护），
     * 所以这里由 onAvailable / onLost 自己记账。回调可能在别的线程，用写时复制集合。 */
    private final Set<Network> networks = new CopyOnWriteArraySet<>();

    private WfNetShm shm;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback callback;

    public WfNetDriver(@NonNull Path shmPath, @Nullable WfNicIdentity identity) {
        this.shmPath = shmPath;
        this.identity = identity;
    }

    /** 建映射并开始跟随网络变化。失败只记日志：网络元数据拿不到不该拖着整个容器起不来。 */
    public void start(@NonNull Context context) {
        if (shm != null) return;

        try {
            shm = new WfNetShm(shmPath);
            if (!shm.layoutSelfCheck()) {
                Log.w(TAG, "Layout self check failed, container will fall back to local sources");
                shm.close();
                shm = null;
                return;
            }
        } catch (IOException e) {
            Log.w(TAG, "Cannot create mapping " + shmPath, e);
            shm = null;
            return;
        }

        connectivityManager = (ConnectivityManager) context.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        if (connectivityManager == null) {
            Log.w(TAG, "No connectivity service, publishing a single static snapshot");
            publishNow();
            return;
        }

        callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                networks.add(network);
                schedulePublish();
            }

            @Override
            public void onLost(@NonNull Network network) {
                /* 网没了要立刻反映成 Down，不能等 debounce —— 否则程序会以为还连着。 */
                networks.remove(network);
                handler.removeCallbacks(publishTask);
                publishNow();
            }

            @Override
            public void onLinkPropertiesChanged(@NonNull Network network, @NonNull LinkProperties lp) {
                schedulePublish();
            }

            @Override
            public void onCapabilitiesChanged(@NonNull Network network,
                                              @NonNull NetworkCapabilities capabilities) {
                schedulePublish();
            }
        };

        try {
            connectivityManager.registerNetworkCallback(new NetworkRequest.Builder().build(), callback);
        } catch (SecurityException e) {
            Log.w(TAG, "ACCESS_NETWORK_STATE missing, publishing a single static snapshot", e);
            callback = null;
        }

        publishNow();
    }

    @Override
    public void close() {
        /* 注销回调要用主线程的 Looper，而 clean() 未必跑在主线程上。
         * 从别的线程直接注销会在框架内部抛 IllegalStateException，表现成退出容器时的崩溃。 */
        if (Looper.myLooper() == Looper.getMainLooper()) closeOnMain();
        else handler.post(this::closeOnMain);
    }

    private void closeOnMain() {
        handler.removeCallbacks(publishTask);

        if (callback != null && connectivityManager != null) {
            try {
                connectivityManager.unregisterNetworkCallback(callback);
            } catch (IllegalArgumentException ignored) {
            }
        }
        callback = null;
        connectivityManager = null;
        networks.clear();

        if (shm != null) {
            shm.close();
            shm = null;
        }
    }

    /* ------------------------------------------------------------------ */

    private void schedulePublish() {
        handler.removeCallbacks(publishTask);
        handler.postDelayed(publishTask, DEBOUNCE_MS);
    }

    private void publishNow() {
        WfNetShm mapping = shm;
        if (mapping == null) return;
        if (connectivityManager == null) {
            mapping.publish(new ArrayList<>(), new ArrayList<>(), 0);
            return;
        }

        List<WfNetShm.Adapter> adapters = new ArrayList<>();
        List<WfNetShm.Route> routes = new ArrayList<>();

        try {
            Network active = connectivityManager.getActiveNetwork();
            List<Network> current = new ArrayList<>(networks);

            /* start() 里会先发一次快照，那时回调大多还没到；至少把默认网络带上，
             * 免得容器在最开始那一刻读到一份空配置。 */
            if (current.isEmpty() && active != null) current.add(active);

            for (Network network : current) {
                if (adapters.size() >= WfNetShm.MAX_ADAPTERS) break;

                LinkProperties lp = connectivityManager.getLinkProperties(network);
                if (lp == null) continue;

                String name = lp.getInterfaceName();
                /* lo 交给容器自己的 ioctl；没有名字的（例如刚建立的网络）跳过。 */
                if (name == null || name.isEmpty() || "lo".equals(name)) continue;

                WfNetShm.Adapter adapter = buildAdapter(lp, network, active);
                if (adapter == null) continue;
                adapters.add(adapter);

                NetworkCapabilities nc = connectivityManager.getNetworkCapabilities(network);
                appendRoutes(routes, lp, nc);
            }

            /* 置位的含义是「以这里为准」。IPv6 与 DNS 容器里没有替代读法；身份与 MAC
             * 容器里虽然能采，但采出来的东西不对（见 buildAdapter 里那段说明）。 */
            for (WfNetShm.Adapter adapter : adapters) {
                adapter.valid |= WfNetShm.V_IPV6 | WfNetShm.V_DNS;
                if (identity != null)
                    adapter.valid |= WfNetShm.V_ALIAS | WfNetShm.V_DESCR | WfNetShm.V_MAC;
            }
        } catch (SecurityException e) {
            Log.w(TAG, "collect failed, keeping the previous snapshot", e);
            return;
        }

        mapping.publish(adapters, routes,
                WfNetShm.F_DNS_FROM_APP | WfNetShm.F_ROUTES_FROM_APP);
    }

    @Nullable
    private WfNetShm.Adapter buildAdapter(@NonNull LinkProperties lp, @NonNull Network network,
                                          @Nullable Network active) {
        String name = lp.getInterfaceName();
        if (name == null) return null;

        WfNetShm.Adapter adapter = new WfNetShm.Adapter();
        adapter.anchor = name;
        adapter.flags = network.equals(active) ? WfNetShm.ADP_PRIMARY : 0;
        adapter.mtu = lp.getMtu();

        /* 呈现成一块普通的有线网卡。
         *
         * 不这么做的话，容器里 SIOCGIFHWADDR 对 wlan0 常常失败，if_type 会落到 OTHER、
         * 物理地址长度为 0，ipconfig 打出来就是 "Unknown adapter wlan0" 并且
         * Physical address 那一行是空的 —— 一眼就能看出这不是台正常机器。
         *
         * 关掉伪装时 if_type 置 0：容器侧对这一项不看有效位，非零就直接用，
         * 留着 6 等于「关不掉」。 */
        if (identity != null) {
            adapter.ifType = 6;                 /* IF_TYPE_ETHERNET_CSMACD */
            adapter.alias = identity.alias();
            adapter.descr = identity.descr();
            adapter.mac = identity.mac();

            /* PCI 身份：wbemprox 据此拼 Win32_NetworkAdapter 的 PNPDeviceID，
             * 不给的话它会退回硬编码的 e1000 加 "The Wine Project"。 */
            WfNetShm.Pnp pnp = new WfNetShm.Pnp();
            pnp.vid = identity.vid();
            pnp.did = identity.did();
            pnp.subsysVid = identity.subsysVid();
            pnp.subsysDid = identity.subsysDid();
            pnp.rev = identity.rev();
            pnp.service = identity.service();
            adapter.pnp = pnp;
        } else {
            adapter.ifType = 0;
        }

        for (LinkAddress link : lp.getLinkAddresses()) {
            InetAddress address = link.getAddress();
            if (address instanceof Inet6Address && adapter.ipv6Count < WfNetShm.MAX_ADDRS) {
                WfNetShm.Ipv6 v6 = new WfNetShm.Ipv6();
                v6.addr = address.getAddress();
                v6.prefix = link.getPrefixLength();
                adapter.ipv6[adapter.ipv6Count++] = v6;
            }
            /* IPv4 不写：容器用 SIOCGIFADDR 读得到，而且更贴合实际绑定的地址。 */
        }

        for (InetAddress dns : lp.getDnsServers()) {
            if (adapter.dnsCount >= WfNetShm.MAX_DNS) break;
            WfNetShm.Dns entry = new WfNetShm.Dns();
            entry.addr = dns.getAddress();
            entry.family = dns instanceof Inet4Address ? 4 : 6;
            adapter.dns[adapter.dnsCount++] = entry;
        }

        return adapter;
    }

    private void appendRoutes(@NonNull List<WfNetShm.Route> routes, @NonNull LinkProperties lp,
                              @Nullable NetworkCapabilities nc) {
        int ifIndex = interfaceIndex(lp.getInterfaceName());
        if (ifIndex <= 0) return;

        /* 没有 VALIDATED 的网络不参与路由表：它的默认路由不该被程序选中。 */
        boolean usable = nc == null || nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);

        for (RouteInfo info : lp.getRoutes()) {
            if (routes.size() >= WfNetShm.MAX_ROUTES) return;

            InetAddress dest = info.getDestination().getAddress();
            int family = dest instanceof Inet4Address ? 4 : 6;

            WfNetShm.Route route = new WfNetShm.Route();
            route.family = family;
            route.prefixLen = info.getDestination().getPrefixLength();
            route.ifIndex = ifIndex;
            /* 没有网关就是直连路由；容器侧按 next_hop 是否为零区分 NETMGMT / LOCAL。 */
            InetAddress gateway = info.getGateway();
            if (gateway != null) route.nextHop = gateway.getAddress();
            /* RouteInfo.getMetric() 是 API 33 才有的，这里用顺序号：容器只需要一个稳定的
             * 相对次序，越靠前越优先。不可用的网络整体后移，压不过可用的那条默认路由。 */
            route.metric = routes.size() + 1;
            if (!usable) route.metric += 10000;
            routes.add(route);
        }
    }

    @Nullable
    private static NetworkInterface networkInterface(@Nullable String name) {
        if (name == null || name.isEmpty()) return null;
        try {
            return NetworkInterface.getByName(name);
        } catch (SocketException e) {
            return null;
        }
    }

    private static int interfaceIndex(@Nullable String name) {
        NetworkInterface nif = networkInterface(name);
        if (nif == null) return 0;
        try {
            return nif.getIndex();
        } catch (IllegalStateException e) {
            return 0;
        }
    }
}
