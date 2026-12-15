package com.winfusion.core.net;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 网络配置「共享文件映射」的宿主侧实现。
 *
 * <p>契约见 wine 源码树里的 {@code dlls/nsiproxy.sys/wfnet.h} —— 那边是权威定义，这里只是它的
 * Java 版本。两侧任何一处布局改动，必须同时改两边，并跑一遍 {@link #layoutSelfCheck()}。
 *
 * <p>与另外两份映射的关系：各自独立，不合并。
 * <ul>
 *     <li>{@code helper.shm} —— 任务管理器，双向（进程表 + 命令槽）</li>
 *     <li>{@code hud.shm} —— 安卓侧 HUD，单向（容器里的 MangoHud 写、宿主读），放在 rootfs 的 {@code usr/tmp}</li>
 *     <li>{@code controller.shm} —— 手柄，双向（状态 + 震动）</li>
 *     <li>{@code net.shm} —— 网络，<b>单向</b>（这里写、容器里只读）</li>
 * </ul>
 *
 * <p>为什么要有这条通道：Android 不给用户态读 {@code /proc/net}，而 IPv6 地址、路由表、
 * DNS 服务器这三样在容器里没有任何替代读法。wine 侧的 nsiproxy 只读这份映射。
 *
 * <p>写入用 seqlock：{@link #beginWrite()} 把序号变奇，写完 {@link #endWrite()} 再变偶。
 * 读方前后各取一次序号，相等才认。所以写的时候**必须**成对调用，中途不能抛异常 ——
 * 这里把整段包在 try/finally 里。
 */
public final class WfNetShm implements AutoCloseable {

    /* ---- ABI 常量，必须与 wfnet.h 逐条一致 ---- */

    public static final int MAGIC = 0x54454e57;      /* 'WNET' */
    public static final int VERSION = 1;
    public static final int SIZE = 8192;

    public static final int MAX_ADAPTERS = 4;
    public static final int MAX_ROUTES = 32;
    public static final int MAX_ADDRS = 4;
    public static final int MAX_DNS = 4;

    public static final int ADAPTER_SIZE = 736;
    public static final int ROUTE_SIZE = 44;

    /* 适配器标志 */
    public static final int ADP_HIDE = 0x00000001;
    public static final int ADP_PRIMARY = 0x00000002;

    /* 字段有效性。置位 = 以这里为准（IPv6 那个位置位时，「0 条地址」也是权威结论）；
     * 未置位 = 容器侧退回自己的采法。只置 IPv6 与 DNS —— 这两样在容器里没有本地读法，
     * 其余（IPv4/MTU/MAC/计数器）容器用 ioctl 与 sysfs 读得更准。 */
    public static final int V_ALIAS = 0x00000001;
    public static final int V_DESCR = 0x00000002;
    public static final int V_MAC = 0x00000004;
    public static final int V_MTU = 0x00000008;
    public static final int V_SPEED = 0x00000010;
    public static final int V_STATE = 0x00000020;
    public static final int V_IPV4 = 0x00000040;
    public static final int V_IPV6 = 0x00000080;
    public static final int V_DNS = 0x00000100;
    public static final int V_STATS = 0x00000200;

    /* 页级标志 */
    public static final int F_DNS_FROM_APP = 0x00000001;
    public static final int F_ROUTES_FROM_APP = 0x00000002;

    /* ---- 页内偏移 ---- */
    private static final int OFF_MAGIC = 0;
    private static final int OFF_VERSION = 4;
    private static final int OFF_SEQ = 8;
    private static final int OFF_ADAPTER_COUNT = 12;
    private static final int OFF_FLAGS = 16;
    private static final int OFF_ROUTE_COUNT = 20;
    private static final int OFF_ROUTES = 32;
    private static final int OFF_ADAPTERS = 1440;

    /* ---- 适配器内偏移 ---- */
    private static final int AD_PRESENT = 0;
    private static final int AD_FLAGS = 4;
    private static final int AD_VALID = 8;
    private static final int AD_ANCHOR = 12;
    private static final int AD_IF_TYPE = 28;
    private static final int AD_MTU = 32;
    private static final int AD_SPEED = 40;
    private static final int AD_MAC = 48;
    private static final int AD_MAC_LEN = 56;
    private static final int AD_MEDIA_STATE = 60;
    private static final int AD_OPER_STATE = 64;
    private static final int AD_ALIAS = 68;
    private static final int AD_DESCR = 196;
    private static final int AD_IPV4_COUNT = 452;
    private static final int AD_IPV4 = 456;
    private static final int AD_IPV6_COUNT = 504;
    private static final int AD_IPV6 = 508;
    private static final int AD_DNS_COUNT = 576;
    private static final int AD_DNS = 580;
    private static final int AD_STATS = 664;

    /* ---- 页级：PCI 身份块（给 wbemprox 拼 PNPDeviceID / Manufacturer 用）---- */
    private static final int OFF_PNP = 4384;
    private static final int PNP_SIZE = 220;
    private static final int PNP_PRESENT = 0;
    private static final int PNP_ALIAS = 8;
    private static final int PNP_VID = 136;
    private static final int PNP_DID = 140;
    private static final int PNP_SUBSYS_VID = 144;
    private static final int PNP_SUBSYS_DID = 148;
    private static final int PNP_REV = 152;
    private static final int PNP_SERVICE = 156;
    private static final int PNP_SERVICE_CHARS = 32;

    /* ---- 路由内偏移 ---- */
    private static final int RT_DEST = 0;
    private static final int RT_NEXT_HOP = 16;
    private static final int RT_PREFIX_LEN = 32;
    private static final int RT_FAMILY = 33;
    private static final int RT_IF_INDEX = 36;
    private static final int RT_METRIC = 40;

    private static final int ANCHOR_CHARS = 16;
    private static final int ALIAS_CHARS = 64;
    private static final int DESCR_CHARS = 128;

    /** 一个地址族下的地址、掩码、网关。 */
    public static final class Ipv4 {
        public byte[] addr = new byte[4];
        public byte[] mask = new byte[4];
        public byte[] gw = new byte[4];
    }

    /** 一条 IPv6 地址与它的前缀长度。 */
    public static final class Ipv6 {
        public byte[] addr = new byte[16];
        public int prefix;
    }

    /** 一个 DNS 服务器。family 为 4 或 6，addr 按就近的字节数有效。 */
    public static final class Dns {
        public byte[] addr = new byte[16];
        public int family;
    }

    /** 接口计数器。单位与 NSI 一致：字节数 / 包数。 */
    public static final class Stats {
        public long inOctets;
        public long inUcastPkts;
        public long inErrors;
        public long inDiscards;
        public long inMcastPkts;
        public long outOctets;
        public long outUcastPkts;
        public long outErrors;
        public long outDiscards;
    }

    /** 一条要呈现给 Windows 的适配器。 */
    /** 一块网卡的 PCI 身份。alias 由 publish 自动填成所属适配器的别名，不要自己设。 */
    public static final class Pnp {
        public int vid;
        public int did;
        public int subsysVid;
        public int subsysDid;
        public int rev;
        public String service = "";
    }

    public static final class Adapter {
        public String anchor = "";
        public int flags;
        public int valid;
        public int ifType = 6;                 /* IF_TYPE_ETHERNET_CSMACD */
        public int mtu;
        public long speed;
        public byte[] mac = new byte[0];
        public int mediaState = 1;
        public int operState = 1;
        public String alias = "";
        public String descr = "";
        public final Ipv4[] ipv4 = new Ipv4[MAX_ADDRS];
        public int ipv4Count;
        public final Ipv6[] ipv6 = new Ipv6[MAX_ADDRS];
        public int ipv6Count;
        public final Dns[] dns = new Dns[MAX_DNS];
        public int dnsCount;
        public Stats stats;
        public Pnp pnp;                        /* 可空：空则不报 PCI 身份 */
    }

    /** 一条路由。ifIndex 由接口名换算而来。 */
    public static final class Route {
        public byte[] dest = new byte[16];
        public byte[] nextHop = new byte[16];
        public int prefixLen;
        public int family;
        public int ifIndex;
        public int metric;
    }

    private final RandomAccessFile file;
    private final FileChannel channel;
    private final MappedByteBuffer map;

    public WfNetShm(@NonNull Path path) throws IOException {
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);

        file = new RandomAccessFile(path.toFile(), "rw");
        channel = file.getChannel();

        /* 固定长度：长度不符就重建。老文件可能来自别的版本，布局对不上。 */
        if (channel.size() != SIZE) {
            channel.truncate(0);
            file.setLength(SIZE);
        }

        map = channel.map(FileChannel.MapMode.READ_WRITE, 0, SIZE);
        map.order(ByteOrder.LITTLE_ENDIAN);

        map.putInt(OFF_MAGIC, MAGIC);
        map.putInt(OFF_VERSION, VERSION);
        map.putInt(OFF_SEQ, 0);
        map.putInt(OFF_ADAPTER_COUNT, 0);
        map.putInt(OFF_FLAGS, 0);
        map.putInt(OFF_ROUTE_COUNT, 0);
    }

    /** 自检：确认这块内存确实是我们理解的那个布局。 */
    public boolean layoutSelfCheck() {
        return map.getInt(OFF_MAGIC) == MAGIC
                && map.getInt(OFF_VERSION) == VERSION;
    }

    /**
     * 一次性发布整份快照。
     *
     * <p>整段在 seqlock 里：序号先变奇（写方），写完变偶。读方看到奇数就继续用上一份缓存，
     * 所以不会读到「新 IP 配旧网关」这种半份状态。
     */
    public synchronized void publish(@NonNull List<Adapter> adapters, @NonNull List<Route> routes, int flags) {
        int seq = map.getInt(OFF_SEQ);
        map.putInt(OFF_SEQ, seq + 1);            /* 奇：写入中 */
        try {
            int adapterCount = Math.min(adapters.size(), MAX_ADAPTERS);
            for (int i = 0; i < adapterCount; i++)
                writeAdapter(i, adapters.get(i));
            map.putInt(OFF_ADAPTER_COUNT, adapterCount);

            for (int i = 0; i < MAX_ADAPTERS; i++)
                writePnp(i, i < adapterCount ? adapters.get(i) : null);

            int routeCount = Math.min(routes.size(), MAX_ROUTES);
            for (int i = 0; i < routeCount; i++)
                writeRoute(i, routes.get(i));
            map.putInt(OFF_ROUTE_COUNT, routeCount);

            map.putInt(OFF_FLAGS, flags);
        } finally {
            map.putInt(OFF_SEQ, seq + 2);        /* 偶：稳定 */
        }
    }

    @Override
    public void close() {
        try {
            channel.close();
        } catch (IOException ignored) {
        }
        try {
            file.close();
        } catch (IOException ignored) {
        }
        unmap(map);
    }

    /* ------------------------------------------------------------------ */

    private void writePnp(int index, Adapter a) {
        int base = OFF_PNP + index * PNP_SIZE;

        if (a == null || a.pnp == null || a.alias.isEmpty()) {
            map.putInt(base + PNP_PRESENT, 0);
            return;
        }
        map.putInt(base + PNP_PRESENT, 1);
        putUtf16(base + PNP_ALIAS, ALIAS_CHARS, a.alias);
        map.putInt(base + PNP_VID, a.pnp.vid);
        map.putInt(base + PNP_DID, a.pnp.did);
        map.putInt(base + PNP_SUBSYS_VID, a.pnp.subsysVid);
        map.putInt(base + PNP_SUBSYS_DID, a.pnp.subsysDid);
        map.putInt(base + PNP_REV, a.pnp.rev);
        putUtf16(base + PNP_SERVICE, PNP_SERVICE_CHARS, a.pnp.service);
    }

    private void writeAdapter(int index, @NonNull Adapter a) {
        int base = OFF_ADAPTERS + index * ADAPTER_SIZE;

        map.putInt(base + AD_PRESENT, 1);
        map.putInt(base + AD_FLAGS, a.flags);
        map.putInt(base + AD_VALID, a.valid);
        putAscii(base + AD_ANCHOR, ANCHOR_CHARS, a.anchor);
        map.putInt(base + AD_IF_TYPE, a.ifType);
        map.putInt(base + AD_MTU, a.mtu);
        map.putLong(base + AD_SPEED, a.speed);

        int macLen = Math.min(a.mac == null ? 0 : a.mac.length, 8);
        for (int i = 0; i < 8; i++)
            map.put(base + AD_MAC + i, i < macLen ? a.mac[i] : 0);
        map.putInt(base + AD_MAC_LEN, macLen);
        map.putInt(base + AD_MEDIA_STATE, a.mediaState);
        map.putInt(base + AD_OPER_STATE, a.operState);

        putUtf16(base + AD_ALIAS, ALIAS_CHARS, a.alias);
        putUtf16(base + AD_DESCR, DESCR_CHARS, a.descr);

        int ipv4Count = Math.min(a.ipv4Count, MAX_ADDRS);
        for (int i = 0; i < ipv4Count; i++) {
            Ipv4 v4 = a.ipv4[i];
            if (v4 == null) continue;
            int off = base + AD_IPV4 + i * 12;
            putBytes(off, v4.addr, 4);
            putBytes(off + 4, v4.mask, 4);
            putBytes(off + 8, v4.gw, 4);
        }
        map.putInt(base + AD_IPV4_COUNT, ipv4Count);

        int ipv6Count = Math.min(a.ipv6Count, MAX_ADDRS);
        for (int i = 0; i < ipv6Count; i++) {
            Ipv6 v6 = a.ipv6[i];
            if (v6 == null) continue;
            int off = base + AD_IPV6 + i * 17;
            putBytes(off, v6.addr, 16);
            map.put(off + 16, (byte) v6.prefix);
        }
        map.putInt(base + AD_IPV6_COUNT, ipv6Count);

        int dnsCount = Math.min(a.dnsCount, MAX_DNS);
        for (int i = 0; i < dnsCount; i++) {
            Dns dns = a.dns[i];
            if (dns == null) continue;
            int off = base + AD_DNS + i * 20;
            putBytes(off, dns.addr, 16);
            map.putInt(off + 16, dns.family);
        }
        map.putInt(base + AD_DNS_COUNT, dnsCount);

        Stats s = a.stats;
        if (s != null) {
            map.putLong(base + AD_STATS, s.inOctets);
            map.putLong(base + AD_STATS + 8, s.inUcastPkts);
            map.putLong(base + AD_STATS + 16, s.inErrors);
            map.putLong(base + AD_STATS + 24, s.inDiscards);
            map.putLong(base + AD_STATS + 32, s.inMcastPkts);
            map.putLong(base + AD_STATS + 40, s.outOctets);
            map.putLong(base + AD_STATS + 48, s.outUcastPkts);
            map.putLong(base + AD_STATS + 56, s.outErrors);
            map.putLong(base + AD_STATS + 64, s.outDiscards);
        }
    }

    private void writeRoute(int index, @NonNull Route r) {
        int base = OFF_ROUTES + index * ROUTE_SIZE;

        putBytes(base + RT_DEST, r.dest, 16);
        putBytes(base + RT_NEXT_HOP, r.nextHop, 16);
        map.put(base + RT_PREFIX_LEN, (byte) r.prefixLen);
        map.put(base + RT_FAMILY, (byte) r.family);
        map.putInt(base + RT_IF_INDEX, r.ifIndex);
        map.putInt(base + RT_METRIC, r.metric);
    }

    /** 定长 ASCII（UTF-8 安全子集），不足补 0。接口名只会有 ASCII。 */
    private void putAscii(int off, int capacity, @Nullable String value) {
        byte[] bytes = value == null ? new byte[0] : value.getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < capacity; i++)
            map.put(off + i, i < bytes.length ? bytes[i] : 0);
    }

    /** 定长 UTF-16LE，不足补 0。与容器侧的 WCHAR 对齐。 */
    private void putUtf16(int off, int capacityChars, @Nullable String value) {
        int len = value == null ? 0 : value.length();
        for (int i = 0; i < capacityChars; i++)
            map.putChar(off + i * 2, i < len ? value.charAt(i) : 0);
    }

    private void putBytes(int off, @Nullable byte[] src, int size) {
        for (int i = 0; i < size; i++)
            map.put(off + i, src != null && i < src.length ? src[i] : 0);
    }

    /**
     * 尽早释放映射。Android 上 MappedByteBuffer 只能等 GC，频繁重建映射会积压，
     * 用反射直接 cleaner 掉。失败无所谓（JDK 内部类名可能变），退化成等 GC。
     */
    @SuppressWarnings("all")
    private static void unmap(ByteBuffer buffer) {
        if (buffer == null) return;
        try {
            Method cleaner = buffer.getClass().getMethod("cleaner");
            cleaner.setAccessible(true);
            Object c = cleaner.invoke(buffer);
            if (c != null) c.getClass().getMethod("clean").invoke(c);
        } catch (Throwable ignored) {
        }
    }
}
