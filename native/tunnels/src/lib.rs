//! Partage P2P, lot 7b (LH-13 à LH-18): the anonymous tunnels of Tribler, driven from Kotlin.
//!
//! ipv8-rust-tunnels (Tribler, GPL-3) builds the circuits, relays the cells, runs the SOCKS5 proxy
//! and the hidden services. In Tribler, Python (py-ipv8) owns the endpoint and gives it the peers.
//! Here this façade owns them instead, without Python: one UDP socket and its Tokio runtime, the
//! tunnel community registered on its prefix, and every packet the Rust side does not handle (the
//! discovery of the tunnel community, the other communities) handed to Kotlin through JNI.
//!
//! Every entry point catches panics: a fault in the engine never unwinds into the JVM.

use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, SocketAddr};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex, OnceLock};

extern crate _rust as ipv8_rust_tunnels;

use arc_swap::{ArcSwap, ArcSwapOption};
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JByteArray, JClass, JIntArray, JObject, JObjectArray, JString, JValue};
use jni::refs::Global;
use jni::strings::JNIString;
use jni::sys::{jboolean, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::{jni_sig, jni_str, Env, EnvUnowned, JavaVM};
use tokio::runtime::Runtime;

use ipv8_rust_tunnels::community::hiddenservices::E2ECallback;
use ipv8_rust_tunnels::community::hiddenservices::HiddenServiceState;
use ipv8_rust_tunnels::community::routing::circuit::{CircuitState, CircuitType};
use ipv8_rust_tunnels::community::routing::peer::{PeerCache, PeerFlag};
use ipv8_rust_tunnels::community::routing::table::RoutingTable;
use ipv8_rust_tunnels::community::settings::TunnelSettings;
use ipv8_rust_tunnels::community::socks5::Socks5Server;
use ipv8_rust_tunnels::community::{Community, TunnelCommunity};
use ipv8_rust_tunnels::crypto::keys::{PrivateKey, PublicKey};
use ipv8_rust_tunnels::peer::{CachedNode, Peer};
use ipv8_rust_tunnels::request_cache::RequestCache;
use ipv8_rust_tunnels::task_manager::TaskManager;
use ipv8_rust_tunnels::transport::buffer::{Buffer, BufferPool};
use ipv8_rust_tunnels::transport::listener::PacketListener;
use ipv8_rust_tunnels::transport::router::PacketRouter;
use ipv8_rust_tunnels::transport::settings::EndpointSettings;
use ipv8_rust_tunnels::transport::stats::Stats;
use ipv8_rust_tunnels::transport::worker::{PacketCallback, WorkerPool};

/// One node: its socket, its runtime and, once started, its tunnel community.
struct Node {
    runtime: Option<Runtime>,
    manager: TaskManager,
    listener: Arc<PacketListener>,
    tx_outbound: flume::Sender<(SocketAddr, Buffer)>,
    community: ArcSwapOption<TunnelCommunity>,
    socks_servers: Arc<ArcSwap<HashMap<SocketAddr, Socks5Server>>>,
    /// Address of the node's own socket: the exit sockets bind to the same interface (never another one).
    local_ip: std::net::IpAddr,
    /// The Kotlin object that receives the packets (kept alive while the node is open).
    _receiver: Receiver,
}

static VM: OnceLock<JavaVM> = OnceLock::new();

fn init_logging() {
    let _ = tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env().unwrap_or_else(|_| "warn".into()),
        )
        .with_target(false)
        .try_init();
}

/// Runs [f], turning an error or a panic into [fallback] and an IllegalStateException (unless a
/// Java exception is already pending: throwing on top of it is undefined). jni 0.22's own guard
/// (with_env + ThrowRuntimeExAndDefault: a RuntimeException and T::default(), not [fallback]) only
/// acts if this handling itself panics. Since jni 0.22 the JNI calls catch the Java exceptions they
/// cause (an array index out of bounds, an OutOfMemoryError…) and return an error, so those reach
/// Kotlin as an IllegalStateException with jni's message too; TunnelTransport treats every
/// exception alike (default value).
fn guarded<'local, T: Default>(
    unowned: &mut EnvUnowned<'local>,
    fallback: T,
    f: impl FnOnce(&mut Env<'local>) -> Result<T, String>,
) -> T {
    unowned
        .with_env(|env| -> jni::errors::Result<T> {
            let outcome = catch_unwind(AssertUnwindSafe(|| f(env)));
            Ok(match outcome {
                Ok(Ok(v)) => v,
                Ok(Err(_)) | Err(_) if env.exception_check() => fallback,
                Ok(Err(e)) => {
                    let _ = env.throw_new(
                        jni_str!("java/lang/IllegalStateException"),
                        JNIString::from(e),
                    );
                    fallback
                }
                Err(_) => {
                    let _ = env.throw_new(
                        jni_str!("java/lang/IllegalStateException"),
                        jni_str!("panique dans le moteur des tunnels"),
                    );
                    fallback
                }
            })
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

fn node<'a>(handle: jlong) -> Result<&'a Node, String> {
    if handle == 0 {
        return Err("nœud fermé".into());
    }
    // SAFETY: the handle is a Box<Node> leaked by nativeOpen and freed only by nativeClose, which
    // the Kotlin side calls once, after every other call (TunnelNode serialises them).
    Ok(unsafe { &*(handle as *const Node) })
}

fn address(env: &Env, ip: &JString, port: jint) -> Result<SocketAddr, String> {
    let ip: String = ip.try_to_string(env).map_err(|e| e.to_string())?;
    let ip: IpAddr = ip
        .parse()
        .map_err(|e: std::net::AddrParseError| e.to_string())?;
    let port = u16::try_from(port).map_err(|_| "port hors limites".to_string())?;
    Ok(SocketAddr::new(ip.to_canonical(), port))
}

/// Opens the UDP socket on [ip]:[port] (0: any free port). Packets the tunnels do not take go to
/// `receiver.onPacket(String ip, int port, byte[] data)`, on a thread of the engine.
#[no_mangle]
pub extern "system" fn Java_fr_lillite_partage_tribler_tunnels_NativeTunnels_open<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    ip: JString<'local>,
    port: jint,
    receiver: JObject<'local>,
) -> jlong {
    guarded(&mut env, 0, |env| {
        let addr = address(env, &ip, port)?;
        open_node(env, &receiver, Opened::Address(addr))
    })
}

/**
 * Takes over a UDP socket the app opened (bound to the chosen network, the VPN's for one): the
 * descriptor is ours from here on, closed with the node.
 */
#[cfg(unix)]
#[no_mangle]
pub extern "system" fn Java_fr_lillite_partage_tribler_tunnels_NativeTunnels_openFd<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    fd: jint,
    receiver: JObject<'local>,
) -> jlong {
    guarded(&mut env, 0, |env| {
        if fd < 0 {
            return Err("descripteur de socket invalide".to_string());
        }
        // SAFETY: the caller hands over a descriptor it no longer uses (a dup of its socket)
        let std_socket =
            unsafe { <std::net::UdpSocket as std::os::fd::FromRawFd>::from_raw_fd(fd) };
        open_node(env, &receiver, Opened::Socket(std_socket))
    })
}

enum Opened {
    Address(SocketAddr),
    Socket(std::net::UdpSocket),
}

/// The Kotlin receiver, kept alive by a global reference shared by the packet and seeder callbacks
/// (jni 0.22's Global is not Clone).
type Receiver = Arc<Global<JObject<'static>>>;

fn open_node(env: &mut Env, receiver: &JObject, opened: Opened) -> Result<jlong, String> {
    {
        init_logging();
        if VM.get().is_none() {
            let vm = env.get_java_vm().map_err(|e| e.to_string())?;
            let _ = VM.set(vm);
        }
        let receiver: Receiver = Arc::new(env.new_global_ref(receiver).map_err(|e| e.to_string())?);
        // Every IPv8 packet (py-ipv8 prefixes start with 0x00 0x02: version 2) that no Rust community
        // takes goes to Kotlin: Content Discovery and the walk share this socket (LH-3, LH-13).
        let settings = Arc::new(ArcSwap::from_pointee(EndpointSettings {
            prefixes: vec![vec![0x00, 0x02]],
            ..EndpointSettings::default()
        }));
        let s = settings.load_full();
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .worker_threads(s.num_threads.clamp(2, 4))
            .thread_name("tribler-tunnels")
            .build()
            .map_err(|e| e.to_string())?;
        let _guard = runtime.enter();
        let socket = match opened {
            Opened::Address(addr) => {
                ipv8_rust_tunnels::util::create_socket(addr).map_err(|e| format!("{e:?}"))?
            }
            Opened::Socket(std_socket) => {
                std_socket
                    .set_nonblocking(true)
                    .map_err(|e| e.to_string())?;
                Arc::new(tokio::net::UdpSocket::from_std(std_socket).map_err(|e| e.to_string())?)
            }
        };
        let local_ip = socket
            .local_addr()
            .map(|a| a.ip())
            .unwrap_or(std::net::IpAddr::from([0, 0, 0, 0]));
        let (tx_outbound, rx_outbound) = flume::bounded::<(SocketAddr, Buffer)>(4096);
        let manager = TaskManager::new(runtime.handle().clone());

        let target = receiver.clone();
        let callback = PacketCallback::Native(Arc::new(move |from: SocketAddr, data: &[u8]| {
            deliver(&target, from, data);
        }));
        let pool = WorkerPool::start_with(&manager, s.worker_tasks, Some(callback));
        let router = Arc::new(PacketRouter::new(
            HashMap::new(),
            settings.clone(),
            pool.tx_rust(),
            pool.tx_python(),
        ));
        let capacity = s.worker_tasks * 128;
        let listener = Arc::new(PacketListener::new(
            socket,
            router,
            Arc::new(Stats::new()),
            BufferPool::new(capacity, 2048),
        ));
        for i in 0..s.recv_tasks {
            let l = listener.clone();
            manager.spawn(&format!("udp-listen-{i}"), async move {
                let _ = l.run_listen_loop(i).await;
            });
        }
        for i in 0..s.send_tasks {
            let l = listener.clone();
            let rx = rx_outbound.clone();
            manager.spawn(&format!("udp-send-{i}"), async move {
                l.run_send_loop(i, rx).await;
            });
        }
        let monitor = listener.clone();
        manager.spawn("pool-monitor", async move {
            monitor.start_pool_monitor(capacity).await;
        });
        drop(_guard);
        let node = Node {
            runtime: Some(runtime),
            manager,
            listener,
            tx_outbound,
            community: ArcSwapOption::empty(),
            socks_servers: Arc::new(ArcSwap::from_pointee(HashMap::new())),
            local_ip,
            _receiver: receiver,
        };
        Ok(Box::into_raw(Box::new(node)) as jlong)
    }
}

/// A hidden seeder reached by an end-to-end circuit: `receiver.onSeeder(byte[] infohash, String ip, int port)`,
/// where ip:port is the circuit's virtual address that libtorrent dials through our SOCKS5 server.
fn e2e_callback(target: Receiver) -> E2ECallback {
    E2ECallback::Rust(Arc::new(
        move |infohash: [u8; 20], ip: IpAddr, port: u16| {
            let vm = VM.get().ok_or_else(|| "machine Java absente".to_string())?;
            // permanent attachment (jni 0.22 has no daemon attachments: an engine never closed
            // keeps a desktop JVM alive, see NativeTunnels.close), local references freed with the
            // frame this call pushes
            vm.attach_current_thread(|env| -> jni::errors::Result<()> {
                let ih = env.byte_array_from_slice(&infohash)?;
                let text = env.new_string(ip.to_string())?;
                let r = env.call_method(
                    &**target,
                    jni_str!("onSeeder"),
                    jni_sig!("([BLjava/lang/String;I)V"),
                    &[
                        JValue::Object(&ih),
                        JValue::Object(&text),
                        JValue::Int(port as jint),
                    ],
                );
                if r.is_err() || env.exception_check() {
                    env.exception_clear();
                }
                Ok(())
            })
            .map_err(|e| e.to_string())
        },
    ))
}

/// A packet for Kotlin: attached to the JVM once per engine thread (kept attached).
fn deliver(target: &Receiver, from: SocketAddr, data: &[u8]) {
    let Some(vm) = VM.get() else { return };
    let _ = vm.attach_current_thread(|env| -> jni::errors::Result<()> {
        let ip = env.new_string(from.ip().to_canonical().to_string())?;
        let bytes = env.byte_array_from_slice(data)?;
        let r = env.call_method(
            &***target,
            jni_str!("onPacket"),
            jni_sig!("(Ljava/lang/String;I[B)V"),
            &[
                JValue::Object(&ip),
                JValue::Int(from.port() as jint),
                JValue::Object(&bytes),
            ],
        );
        if r.is_err() || env.exception_check() {
            env.exception_clear();
        }
        Ok(())
    });
}

#[no_mangle]
pub extern "system" fn Java_fr_lillite_partage_tribler_tunnels_NativeTunnels_localPort<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> jint {
    guarded(&mut env, -1, |_| {
        Ok(node(handle)?.listener.local_addr().port() as jint)
    })
}

/// Sends one datagram (the discovery of the communities, written by Kotlin).
#[no_mangle]
pub extern "system" fn Java_fr_lillite_partage_tribler_tunnels_NativeTunnels_send<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    ip: JString<'local>,
    port: jint,
    data: JByteArray<'local>,
) -> jboolean {
    guarded(&mut env, JNI_FALSE, |env| {
        let n = node(handle)?;
        let to = address(env, &ip, port)?;
        let bytes = env.convert_byte_array(&data).map_err(|e| e.to_string())?;
        Ok(
            if n.tx_outbound
                .try_send((to, Buffer::new(bytes, None)))
                .is_ok()
            {
                JNI_TRUE
            } else {
                JNI_FALSE
            },
        )
    })
}

/// A community that knows itself by a Weak only: nothing keeps it once the node lets it go.
fn new_community(
    prefix: [u8; 22],
    rt: RoutingTable,
    socks_servers: Arc<ArcSwap<HashMap<SocketAddr, Socks5Server>>>,
    local_addr: SocketAddr,
    seeder: E2ECallback,
) -> Result<Arc<TunnelCommunity>, String> {
    let community = Arc::new(TunnelCommunity {
        prefix,
        rt,
        request_cache: RequestCache::new(),
        peer_cache: PeerCache::new(),
        self_handle: OnceLock::new(),
        socks_servers,
        local_addr,
        hs_state: Arc::new(HiddenServiceState::with_callback(Some(seeder))),
    });
    community
        .self_handle
        .set(Arc::downgrade(&community))
        .map_err(|_| "communauté déjà liée".to_string())?;
    Ok(community)
}

/// Starts the tunnel community on [prefix] (22 bytes) with our key (LibNaCLSK, 74 bytes).
/// [flags]: what we offer to others (PeerFlag bits; 0 by default: neither relay nor exit).
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_fr_lillite_partage_tribler_tunnels_NativeTunnels_start<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    key: JByteArray<'local>,
    prefix: JByteArray<'local>,
    min_circuits: jint,
    max_circuits: jint,
    flags: jint,
) -> jboolean {
    guarded(&mut env, JNI_FALSE, |env| {
        let n = node(handle)?;
        if n.community.load().is_some() {
            return Ok(JNI_TRUE);
        }
        let key = env.convert_byte_array(&key).map_err(|e| e.to_string())?;
        let prefix: [u8; 22] = env
            .convert_byte_array(&prefix)
            .map_err(|e| e.to_string())?
            .try_into()
            .map_err(|_| "préfixe de 22 octets attendu".to_string())?;
        let sk = PrivateKey::from_bytes(&key)?;
        let mut settings = TunnelSettings::default();
        settings.prefix = prefix.to_vec();
        settings.min_circuits = min_circuits.clamp(0, 32) as u8;
        settings.max_circuits = max_circuits.clamp(settings.min_circuits as jint, 32) as u8;
        settings.peer_flags = flags_of(flags);
        // the default exit socket is [::]:0, which fails on a phone without IPv6: IPv4 like the rest, and
        // on the interface of the node's own socket when one was chosen (an exit never leaves by another one)
        let exit_ip = match n.local_ip {
            std::net::IpAddr::V4(v4) => std::net::IpAddr::V4(v4),
            _ => std::net::IpAddr::from([0, 0, 0, 0]),
        };
        settings.exit_addr = SocketAddr::new(exit_ip, 0);
        let settings = Arc::new(ArcSwap::from_pointee(settings));
        let handle_rt = n.manager.handle.clone();
        let _guard = handle_rt.enter();
        let community = new_community(
            prefix,
            RoutingTable::new(
                n.tx_outbound.clone(),
                sk,
                settings,
                TaskManager::new(handle_rt.clone()),
            ),
            n.socks_servers.clone(),
            n.listener.local_addr(),
            e2e_callback(n._receiver.clone()),
        )?;
        let router = n.listener.router();
        let mut active = router.communities.load_full().as_ref().clone();
        active.insert(prefix, Community::Tunnel(community.clone()));
        router.communities.store(Arc::new(active));
        TunnelCommunity::start(&community);
        n.community.store(Some(community));
        Ok(JNI_TRUE)
    })
}

/// LH-16: what we do for others, changed while running (relay only on Wi-Fi and charging, the rate
/// ceiling…): with no flag, a CREATE from another peer is ignored by the engine itself.
#[no_mangle]
pub extern "system" fn Java_fr_lillite_partage_tribler_tunnels_NativeTunnels_setFlags<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    flags: jint,
) {
    guarded(&mut env, (), |_| {
        let c = community(handle)?;
        let mut s = (**c.rt.settings.load()).clone();
        s.peer_flags = flags_of(flags);
        c.rt.settings.store(Arc::new(s));
        Ok(())
    })
}

fn flags_of(bits: jint) -> HashSet<PeerFlag> {
    [
        PeerFlag::Relay,
        PeerFlag::ExitBt,
        PeerFlag::ExitIpv8,
        PeerFlag::SpeedTest,
        PeerFlag::ExitBackup,
        PeerFlag::ExitHttp,
    ]
    .into_iter()
    .filter(|f| bits & (*f as jint) != 0)
    .collect()
}

fn community(handle: jlong) -> Result<Arc<TunnelCommunity>, String> {
    node(handle)?
        .community
        .load_full()
        .ok_or_else(|| "tunnels non démarrés".to_string())
}

/// The peers of the tunnel community, as the discovery knows them (replaces the previous list).
#[no_mangle]
pub extern "system" fn Java_fr_lillite_partage_tribler_tunnels_NativeTunnels_setPeers<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    ips: JObjectArray<'local, JString<'local>>,
    ports: JIntArray<'local>,
    keys: JObjectArray<'local, JByteArray<'local>>,
    flags: JIntArray<'local>,
) -> jint {
    guarded(&mut env, -1, |env| {
        let c = community(handle)?;
        let n = ips.len(env).map_err(|e| e.to_string())?;
        let mut port_buf = vec![0; n];
        let mut flag_buf = vec![0; n];
        ports
            .get_region(env, 0, &mut port_buf)
            .map_err(|e| e.to_string())?;
        flags
            .get_region(env, 0, &mut flag_buf)
            .map_err(|e| e.to_string())?;
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs();
        let mut entries = Vec::with_capacity(n);
        for i in 0..n {
            let ip: JString = ips.get_element(env, i).map_err(|e| e.to_string())?;
            let Ok(addr) = address(env, &ip, port_buf[i]) else {
                continue;
            };
            let key: JByteArray = keys.get_element(env, i).map_err(|e| e.to_string())?;
            let key = env.convert_byte_array(&key).map_err(|e| e.to_string())?;
            let Ok(public_key) = PublicKey::from_bytes(&key) else {
                continue;
            };
            entries.push(CachedNode {
                peer: Peer {
                    address: addr,
                    public_key,
                    private_key: None,
                },
                metadata: flags_of(flag_buf[i]),
                last_seen: now,
            });
        }
        let kept = entries.len() as jint;
        c.peer_cache.replace_snapshot(entries);
        Ok(kept)
    })
}

/// Our address as seen from outside (from the discovery), for the hidden services.
#[no_mangle]
pub extern "system" fn Java_fr_lillite_partage_tribler_tunnels_NativeTunnels_setWan<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    ip: JString<'local>,
    port: jint,
) {
    guarded(&mut env, (), |env| {
        let addr = address(env, &ip, port)?;
        community(handle)?
            .rt
            .runtime
            .my_estimated_wan
            .store(Some(Arc::new(addr)));
        Ok(())
    })
}

/// A SOCKS5 proxy on 127.0.0.1 whose traffic goes through circuits of [hops] hops; its port.
#[no_mangle]
pub extern "system" fn Java_fr_lillite_partage_tribler_tunnels_NativeTunnels_socks5<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    port: jint,
    hops: jint,
) -> jint {
    guarded(&mut env, -1, |_| {
        let c = community(handle)?;
        let n = node(handle)?;
        let port = u16::try_from(port).map_err(|_| "port hors limites".to_string())?;
        let hops = hops.clamp(1, 3) as u8;
        let got = n
            .manager
            .handle
            .block_on(async move { c.start_socks5_server(port, hops).await })?;
        Ok(got as jint)
    })
}

/// Joins the hidden-service swarm of [infohash] (20 bytes): end-to-end circuits to its seeders.
#[no_mangle]
pub extern "system" fn Java_fr_lillite_partage_tribler_tunnels_NativeTunnels_joinSwarm<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    infohash: JByteArray<'local>,
    hops: jint,
    seeding: jboolean,
) -> jboolean {
    guarded(&mut env, JNI_FALSE, |env| {
        let ih: [u8; 20] = env
            .convert_byte_array(&infohash)
            .map_err(|e| e.to_string())?
            .try_into()
            .map_err(|_| "empreinte de 20 octets attendue".to_string())?;
        community(handle)?.join_swarm(ih, hops.clamp(1, 3) as u8, seeding == JNI_TRUE)?;
        Ok(JNI_TRUE)
    })
}

#[no_mangle]
pub extern "system" fn Java_fr_lillite_partage_tribler_tunnels_NativeTunnels_leaveSwarm<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    infohash: JByteArray<'local>,
) {
    guarded(&mut env, (), |env| {
        let ih = env
            .convert_byte_array(&infohash)
            .map_err(|e| e.to_string())?;
        community(handle)?.leave_swarm(&ih);
        Ok(())
    })
}

/// Circuits: ready data circuits, those being built, relays we carry for others, exits.
#[no_mangle]
pub extern "system" fn Java_fr_lillite_partage_tribler_tunnels_NativeTunnels_counts<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> JString<'local> {
    guarded(&mut env, JString::null(), |env| {
        let text = match node(handle)?.community.load_full() {
            None => "{\"running\":false}".to_string(),
            Some(c) => {
                let circuits = c.rt.circuits.load();
                let ready = circuits
                    .values()
                    .filter(|x| {
                        x.state() == CircuitState::Ready && x.circuit_type == CircuitType::Data
                    })
                    .count();
                let building = circuits
                    .values()
                    .filter(|x| x.state() == CircuitState::Extending)
                    .count();
                let hidden = circuits
                    .values()
                    .filter(|x| x.circuit_type != CircuitType::Data)
                    .count();
                // bytes of what is open now (a closed circuit leaves the sums: the caller keeps its own totals)
                let ours: u64 = circuits
                    .values()
                    .map(|x| {
                        x.stats.bytes_up.load(Ordering::Relaxed)
                            + x.stats.bytes_down.load(Ordering::Relaxed)
                    })
                    .sum();
                let relays = c.rt.relays.load();
                let mut seen = HashSet::new();
                let relayed: u64 = relays
                    .values()
                    .filter(|r| seen.insert(r.circuit_id_fw))
                    .map(|r| {
                        r.stats.bytes_up.load(Ordering::Relaxed)
                            + r.stats.bytes_down.load(Ordering::Relaxed)
                    })
                    .sum();
                let exits = c.rt.exits.load();
                let exited: u64 = exits
                    .values()
                    .map(|e| {
                        e.stats.bytes_up.load(Ordering::Relaxed)
                            + e.stats.bytes_down.load(Ordering::Relaxed)
                    })
                    .sum();
                format!(
                    "{{\"running\":true,\"ready\":{ready},\"building\":{building},\"hidden\":{hidden},\"relays\":{},\"exits\":{},\"peers\":{},\"ourBytes\":{ours},\"relayBytes\":{relayed},\"exitBytes\":{exited}}}",
                    seen.len(),
                    exits.len(),
                    c.peer_cache.entries.lock().map(|e| e.len()).unwrap_or(0),
                )
            }
        };
        env.new_string(text).map_err(|e| e.to_string())
    })
}

static CLOSING: Mutex<()> = Mutex::new(());

/// Stops the circuits (DESTROY sent), the proxies and the socket, then frees the node.
#[no_mangle]
pub extern "system" fn Java_fr_lillite_partage_tribler_tunnels_NativeTunnels_close<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    timeout_secs: jint,
) {
    guarded(&mut env, (), |_| {
        let _lock = CLOSING.lock().unwrap_or_else(|p| p.into_inner());
        if handle == 0 {
            return Ok(());
        }
        // SAFETY: see node(); this is the last call on this handle.
        let mut n = unsafe { Box::from_raw(handle as *mut Node) };
        let secs = timeout_secs.clamp(0, 30) as u64;
        let h = n.manager.handle.clone();
        if let Some(c) = n.community.swap(None) {
            let tm = c.rt.task_manager.clone();
            h.block_on(async move {
                tm.shutdown(secs).await;
                c.shutdown().await;
            });
        }
        n.socks_servers.store(Arc::new(HashMap::new()));
        let tm = n.manager.clone();
        h.block_on(async move { tm.shutdown(secs).await });
        if let Some(rt) = n.runtime.take() {
            rt.shutdown_background();
        }
        Ok(())
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Each « Tout arrêter » kept the whole community (circuits, caches, callbacks) in memory.
    #[test]
    fn a_stopped_community_is_freed() {
        let runtime = Runtime::new().unwrap();
        let _guard = runtime.enter();
        let (tx, _rx) = flume::bounded::<(SocketAddr, Buffer)>(64);
        let settings = TunnelSettings {
            prefix: vec![0; 22],
            min_circuits: 1,
            ..TunnelSettings::default()
        };
        let community = new_community(
            [0; 22],
            RoutingTable::new(
                tx,
                PrivateKey::generate("curve25519").unwrap(),
                Arc::new(ArcSwap::from_pointee(settings)),
                TaskManager::new(runtime.handle().clone()),
            ),
            Arc::default(),
            "127.0.0.1:1".parse().unwrap(),
            E2ECallback::Rust(Arc::new(|_, _, _| Ok(()))),
        )
        .unwrap();
        TunnelCommunity::start(&community);
        // its periodic tasks have run, each holding the community while it works
        std::thread::sleep(std::time::Duration::from_millis(1500));
        assert!(Arc::ptr_eq(&community, &community.handle()));
        let left = Arc::downgrade(&community);
        let tasks = community.rt.task_manager.clone();
        runtime.block_on(async move {
            tasks.shutdown(5).await;
            community.shutdown().await;
        });
        assert!(left.upgrade().is_none(), "{} références restent", left.strong_count());
    }
}
