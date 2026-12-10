package io.github.gcbond.openhc.core.auth

import io.github.gcbond.openhc.core.auth.crypto.Ed25519Keys
import io.github.gcbond.openhc.core.auth.crypto.Sha256
import io.github.gcbond.openhc.core.common.identity.AuthServiceIdentity
import io.github.gcbond.openhc.core.common.toHex
import java.io.IOException

/**
 * 认证服务身份的摘要：SHA-256(packageName || serviceType)，32 字节。
 * 信任记录按它分区：换了身份资产里的认证服务身份，旧记录自然不再匹配。
 */
class ServiceId private constructor(private val bytes: ByteArray) {
    fun toByteArray(): ByteArray = bytes.copyOf()

    override fun equals(other: Any?): Boolean = other is ServiceId && other.bytes.contentEquals(bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = "ServiceId(${bytes.copyOf(4).toHex()}…)"

    companion object {
        const val SIZE = 32

        fun of(service: AuthServiceIdentity): ServiceId = ServiceId(
            Sha256.digest(service.packageName.toByteArray(Charsets.UTF_8), service.serviceType.toByteArray(Charsets.UTF_8)),
        )

        fun fromBytes(bytes: ByteArray): ServiceId {
            require(bytes.size == SIZE) { "ServiceId 必须是 32 字节" }
            return ServiceId(bytes.copyOf())
        }
    }
}

/**
 * 本机长期身份：Ed25519 密钥对，用 32 字节私钥种子表示。按（服务身份, 本机认证身份）区分。
 * 私钥只在内存和平台层的安全存储里，[toString] 不输出。
 */
class LocalIdentity(val serviceId: ServiceId, authId: ByteArray, privateKey: ByteArray) {
    private val id = authId.copyOf()
    private val seed = privateKey.copyOf()

    init {
        require(id.size in 1..AccessoryAuthConfig.MAX_AUTH_ID_BYTES) { "authId 长度必须是 1～64 字节" }
        require(seed.size == Ed25519Keys.KEY_LENGTH) { "私钥必须是 32 字节" }
    }

    /** Ed25519 公钥（由私钥推出）。 */
    val publicKey: ByteArray = Ed25519Keys.publicKey(seed)
        get() = field.copyOf()

    val authId: ByteArray get() = id.copyOf()

    val privateKey: ByteArray get() = seed.copyOf()

    internal fun sign(message: ByteArray): ByteArray = Ed25519Keys.sign(seed, message)

    internal fun matches(serviceId: ServiceId, authId: ByteArray): Boolean =
        this.serviceId == serviceId && id.contentEquals(authId)

    override fun toString(): String = "LocalIdentity(${id.size} 字节身份，私钥不显示)"
}

/**
 * 已信任的对端：配对时交换得到的 Ed25519 长期公钥。按（服务身份, 对端认证身份）区分。
 *
 * [userType]、[pairType] 沿用认证库的取值：车机记下的手机都是控制端（1），经 PIN 绑定（0）。
 */
class TrustedPeer(
    val serviceId: ServiceId,
    authId: ByteArray,
    publicKey: ByteArray,
    val userType: Int = USER_TYPE_CONTROLLER,
    val pairType: Int = PAIR_TYPE_BIND,
) {
    private val id = authId.copyOf()
    private val key = publicKey.copyOf()

    init {
        require(id.size in 1..AccessoryAuthConfig.MAX_AUTH_ID_BYTES) { "authId 长度必须是 1～64 字节" }
        require(key.size == Ed25519Keys.KEY_LENGTH) { "公钥必须是 32 字节" }
        require(userType in 0..255 && pairType in 0..255) { "userType/pairType 越界" }
    }

    val authId: ByteArray get() = id.copyOf()

    val publicKey: ByteArray get() = key.copyOf()

    internal fun matches(serviceId: ServiceId, authId: ByteArray): Boolean =
        this.serviceId == serviceId && id.contentEquals(authId)

    override fun toString(): String = "TrustedPeer(${id.size} 字节身份, userType=$userType, pairType=$pairType)"

    companion object {
        const val USER_TYPE_ACCESSORY = 0
        const val USER_TYPE_CONTROLLER = 1
        const val PAIR_TYPE_BIND = 0
        const val PAIR_TYPE_AUTH = 1
    }
}

/**
 * 长期身份与信任关系的存储接口。core 只定义接口和一个内存实现；落盘（以及加密保护私钥）由平台层实现。
 *
 * 认证只在首次配对成功时写一次（[commitPairing]），失败的会话不改动存储。
 */
interface TrustStore {
    fun findLocalIdentity(serviceId: ServiceId, authId: ByteArray): LocalIdentity?

    fun findPeer(serviceId: ServiceId, authId: ByteArray): TrustedPeer?

    /**
     * 首次配对成功：一次性写入本机长期身份（可能是本次新生成的，也可能已存在）和对端记录，
     * 同一身份的旧记录被覆盖。写不进去就抛 [IOException]，本次配对按失败处理。
     */
    @Throws(IOException::class)
    fun commitPairing(identity: LocalIdentity, peer: TrustedPeer)

    /**
     * 删掉某台对端的配对记录，返回是否真的删掉了。
     *
     * 用户在车机上「删除已连接设备」时用。只删对端记录，绝不动本机的长期身份
     * （[TrustStoreSnapshot.identities]）：那是车机自己的密钥，删了会影响其它已配对的手机。
     * 默认实现不删（内存实现与落盘实现各自覆盖）。
     */
    fun removePeer(serviceId: ServiceId, authId: ByteArray): Boolean = false

    /**
     * 把某台对端标记为「待重配」：本机的记录照旧留着，但它下次按免码回连（has_pin=false）来时按未信任处理，
     * 界面直接显示「二维码 + 配对码」，让用户在手机上删掉旧记录再重新扫码。
     *
     * 对端明确拒绝免码回连（errorCode=17，手机上没存下车机公钥）时用这个，不再删记录：
     * 删记录会让用户在车机上看不出发生了什么，也丢掉了「这台手机配过」的痕迹。
     * 默认实现不做事。
     */
    fun markReconnectPending(serviceId: ServiceId, authId: ByteArray) {}

    /** 这台对端是否被标记成「待重配」；待重配期间不拿它的旧公钥做免码回连。 */
    fun isReconnectPending(serviceId: ServiceId, authId: ByteArray): Boolean = false

    /** 清掉「待重配」标记（重新配对写库成功、或用户删掉这台设备时）。默认实现不做事。 */
    fun clearReconnectPending(serviceId: ServiceId, authId: ByteArray) {}

    /**
     * 某台对端认证成功（免码回连跑通）时调用，平台层据此更新「最后连接时间」这类旁路元数据。
     * 默认实现不做事。
     */
    fun noteConnected(serviceId: ServiceId, authId: ByteArray) {}

    // ------------------------------------------------------------ 配对记录的时间戳（0.3.22）

    /**
     * 这条配对记录是哪一刻写进库的（墙钟毫秒）。没有记录时返回 null。
     *
     * 两个用途：①诊断导出把「车机记录写入时间」和手机端日志的报错时间直接对齐；
     * ②区分「刚写下的新记录」和「跑了很久的老记录」。默认实现返回 null。
     */
    fun pairingWrittenAt(serviceId: ServiceId, authId: ByteArray): Long? = null

    /**
     * 这条配对记录最后一次被对端真机确认过的时刻（墙钟毫秒）。默认实现返回 null。
     *
     * 「真机确认」0.3.23 起只认一种证据：会话真的跑进数据通道（见 [AccessoryAuthenticator.noteFullyConnected]）。
     * 0x0012 AUTH_ACK 在本链路实测从不出现，只能算「写库确认」；只有写库时间、没有确认时间的记录
     * 一律按「未配对」处理，不再发免码回连。
     */
    fun pairingVerifiedAt(serviceId: ServiceId, authId: ByteArray): Long? = null

    /** 记下配对记录的写入时刻（[confirmPairing] 写库成功后立刻调用）。默认实现不做事。 */
    fun markPairingWritten(serviceId: ServiceId, authId: ByteArray, wallClockMillis: Long) {}

    /** 记下对端真机确认的时刻。默认实现不做事。 */
    fun markPairingVerified(serviceId: ServiceId, authId: ByteArray, wallClockMillis: Long) {}

    /**
     * 清掉「真机确认」时刻：对端明确拒绝免码回连（errorCode=17）时，这条记录不再算已验证。
     * 默认实现不做事。
     */
    fun clearPairingVerified(serviceId: ServiceId, authId: ByteArray) {}

    /**
     * 0.3.23：信任库里当前配对记录条数。
     *
     * 0x8080 拒绝点与诊断导出用它说明“本机到底存了几条记录”。默认 0。
     */
    fun peerRecordCount(): Int = 0
}

/** 存储内容的快照，用于持久化（见 [TrustStoreCodec]）。 */
class TrustStoreSnapshot(identities: List<LocalIdentity>, peers: List<TrustedPeer>) {
    val identities: List<LocalIdentity> = identities.toList()
    val peers: List<TrustedPeer> = peers.toList()

    init {
        for (i in this.identities.indices) {
            for (j in 0 until i) {
                require(!this.identities[j].matches(this.identities[i].serviceId, this.identities[i].authId)) {
                    "本机身份重复"
                }
            }
        }
        for (i in this.peers.indices) {
            for (j in 0 until i) {
                require(!this.peers[j].matches(this.peers[i].serviceId, this.peers[i].authId)) { "对端记录重复" }
            }
        }
    }

    override fun toString(): String = "TrustStoreSnapshot(${identities.size} 个本机身份, ${peers.size} 个对端)"

    companion object {
        val EMPTY = TrustStoreSnapshot(emptyList(), emptyList())
    }
}

/** 内存里的 [TrustStore]：测试用，也可以由平台层包一层做落盘。线程安全。 */
class InMemoryTrustStore(initial: TrustStoreSnapshot = TrustStoreSnapshot.EMPTY) : TrustStore {
    private val identities = initial.identities.toMutableList()
    private val peers = initial.peers.toMutableList()

    /** 被标记成「待重配」的对端（authId 十六进制）。记录本身还在 [peers] 里。 */
    private val reconnectPending = linkedSetOf<String>()

    @Synchronized
    override fun findLocalIdentity(serviceId: ServiceId, authId: ByteArray): LocalIdentity? =
        identities.firstOrNull { it.matches(serviceId, authId) }

    @Synchronized
    override fun findPeer(serviceId: ServiceId, authId: ByteArray): TrustedPeer? =
        peers.firstOrNull { it.matches(serviceId, authId) }

    @Synchronized
    override fun commitPairing(identity: LocalIdentity, peer: TrustedPeer) {
        identities.removeAll { it.matches(identity.serviceId, identity.authId) }
        identities.add(identity)
        peers.removeAll { it.matches(peer.serviceId, peer.authId) }
        peers.add(peer)
    }

    /** 删除一台手机的信任记录（例如用户在车机上「忘记此设备」）。 */
    @Synchronized
    override fun removePeer(serviceId: ServiceId, authId: ByteArray): Boolean {
        val removed = peers.removeAll { it.matches(serviceId, authId) }
        val hex = authId.toHex()
        reconnectPending.remove(hex)
        pairingWritten.remove(hex)
        pairingVerified.remove(hex)
        return removed
    }

    @Synchronized
    override fun markReconnectPending(serviceId: ServiceId, authId: ByteArray) {
        reconnectPending.add(authId.toHex())
    }

    @Synchronized
    override fun isReconnectPending(serviceId: ServiceId, authId: ByteArray): Boolean =
        reconnectPending.contains(authId.toHex())

    @Synchronized
    override fun clearReconnectPending(serviceId: ServiceId, authId: ByteArray) {
        reconnectPending.remove(authId.toHex())
    }

    // ------------------------------------------------------------ 配对记录的时间戳（0.3.22 起）

    /** 配对记录的写入时刻（authId 十六进制 → 墙钟毫秒），删记录时一并清掉。 */
    private val pairingWritten = HashMap<String, Long>()

    /** 配对记录被真机确认的时刻；缺席表示只写过库、还没被真机确认过。 */
    private val pairingVerified = LinkedHashMap<String, Long>()

    @Synchronized
    override fun pairingWrittenAt(serviceId: ServiceId, authId: ByteArray): Long? = pairingWritten[authId.toHex()]

    @Synchronized
    override fun pairingVerifiedAt(serviceId: ServiceId, authId: ByteArray): Long? = pairingVerified[authId.toHex()]

    @Synchronized
    override fun markPairingWritten(serviceId: ServiceId, authId: ByteArray, wallClockMillis: Long) {
        pairingWritten[authId.toHex()] = wallClockMillis
    }

    @Synchronized
    override fun markPairingVerified(serviceId: ServiceId, authId: ByteArray, wallClockMillis: Long) {
        val hex = authId.toHex()
        if (!pairingWritten.containsKey(hex)) pairingWritten[hex] = wallClockMillis
        pairingVerified[hex] = wallClockMillis
    }

    @Synchronized
    override fun clearPairingVerified(serviceId: ServiceId, authId: ByteArray) {
        pairingVerified.remove(authId.toHex())
    }


    /** 0.3.23：信任库里的配对记录条数，供 0x8080 拒绝点与诊断自证 */
    @Synchronized
    override fun peerRecordCount(): Int = peers.size
    @Synchronized
    fun snapshot(): TrustStoreSnapshot = TrustStoreSnapshot(identities, peers)
}
