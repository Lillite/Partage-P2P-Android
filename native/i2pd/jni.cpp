// JNI bridge between fr.lillite.partage.i2p.I2pdNative and the i2pd router.
// The router can be initialised once per process (i2pd's option table is global): the app runs it
// in its own process, which ends to stop the router for good.
#include <jni.h>
#include <atomic>
#include <exception>
#include <mutex>
#include <string>
#include <vector>
#include "Daemon.h"
#include "RouterContext.h"
#include "Transports.h"
#include "Tunnel.h"
#include "NetDb.hpp"
#include "ClientContext.h"
#include "version.h"

namespace
{
	std::mutex g_Lock;
	std::atomic<bool> g_Initialized { false };
	std::atomic<bool> g_Running { false };

	std::string ToString (JNIEnv * env, jstring s)
	{
		if (!s) return {};
		const char * c = env->GetStringUTFChars (s, nullptr);
		std::string r (c ? c : "");
		if (c) env->ReleaseStringUTFChars (s, c);
		return r;
	}

	jstring Error (JNIEnv * env, const std::string& e)
	{
		return e.empty () ? nullptr : env->NewStringUTF (e.c_str ());
	}

	template<typename F> jstring Guard (JNIEnv * env, F f)
	{
		try { return Error (env, f ()); }
		catch (std::exception& e) { return Error (env, std::string ("i2pd : ") + e.what ()); }
		catch (...) { return Error (env, "i2pd : erreur inconnue"); }
	}
}

extern "C"
{
	JNIEXPORT jstring JNICALL Java_fr_lillite_partage_i2p_I2pdNative_version (JNIEnv * env, jclass)
	{
		return env->NewStringUTF (I2PD_VERSION);
	}

	JNIEXPORT jstring JNICALL Java_fr_lillite_partage_i2p_I2pdNative_init (JNIEnv * env, jclass, jstring jdataDir, jobjectArray jargs)
	{
		std::string dataDir = ToString (env, jdataDir);
		std::vector<std::string> args { "i2pd" };
		jsize n = jargs ? env->GetArrayLength (jargs) : 0;
		for (jsize i = 0; i < n; i++)
		{
			auto a = static_cast<jstring>(env->GetObjectArrayElement (jargs, i));
			args.push_back (ToString (env, a));
			env->DeleteLocalRef (a);
		}
		return Guard (env, [&]() -> std::string
		{
			std::lock_guard<std::mutex> l(g_Lock);
			if (g_Initialized) return "déjà initialisé dans ce processus";
			std::vector<char *> argv;
			for (auto& a: args) argv.push_back (a.data ());
			argv.push_back (nullptr);
			Daemon.setDataDir (dataDir);
			if (!Daemon.init (static_cast<int>(args.size ()), argv.data ())) return "initialisation refusée";
			g_Initialized = true;
			return {};
		});
	}

	JNIEXPORT jstring JNICALL Java_fr_lillite_partage_i2p_I2pdNative_start (JNIEnv * env, jclass)
	{
		return Guard (env, []() -> std::string
		{
			std::lock_guard<std::mutex> l(g_Lock);
			if (!g_Initialized) return "non initialisé";
			if (g_Running) return {};
			if (!Daemon.start ()) return "démarrage refusé";
			g_Running = true;
			return {};
		});
	}

	JNIEXPORT void JNICALL Java_fr_lillite_partage_i2p_I2pdNative_stop (JNIEnv *, jclass)
	{
		std::lock_guard<std::mutex> l(g_Lock);
		if (!g_Running.exchange (false)) return;
		try { Daemon.stop (); } catch (...) {}
	}

	JNIEXPORT void JNICALL Java_fr_lillite_partage_i2p_I2pdNative_setOnline (JNIEnv *, jclass, jboolean online)
	{
		std::lock_guard<std::mutex> l(g_Lock);
		if (g_Running) i2p::transport::transports.SetOnline (online);
	}

	/** Fills [out] (see I2pdNative.Status for the order); false while the router is not running. */
	JNIEXPORT jboolean JNICALL Java_fr_lillite_partage_i2p_I2pdNative_status (JNIEnv * env, jclass, jlongArray jout)
	{
		const int size = 14;
		if (!jout || env->GetArrayLength (jout) < size) return JNI_FALSE;
		jlong s[size] = {};
		// not while the router starts or stops (its objects are being made or freed); a caller
		// never waits for a stop: no answer this time
		std::unique_lock<std::mutex> l(g_Lock, std::try_to_lock);
		if (!l.owns_lock () || !g_Running) return JNI_FALSE;
		try
		{
			s[0] = i2p::context.GetStatus ();
			s[1] = i2p::context.GetStatusV6 ();
			s[2] = i2p::context.GetError ();
			s[3] = i2p::context.GetUptime ();
			s[4] = i2p::transport::transports.GetInBandwidth15s ();
			s[5] = i2p::transport::transports.GetOutBandwidth15s ();
			s[6] = i2p::tunnel::tunnels.CountInboundTunnels ();
			s[7] = i2p::tunnel::tunnels.CountOutboundTunnels ();
			s[8] = i2p::tunnel::tunnels.CountTransitTunnels ();
			s[9] = i2p::tunnel::tunnels.GetTunnelCreationSuccessRate ();
			s[10] = i2p::data::netdb.GetNumRouters ();
			s[11] = i2p::client::context.GetSAMBridge () ? 1 : 0;
			s[12] = i2p::transport::transports.GetTotalReceivedBytes ();
			s[13] = i2p::transport::transports.GetTotalSentBytes ();
		}
		catch (...) { return JNI_FALSE; }
		env->SetLongArrayRegion (jout, 0, size, s);
		return JNI_TRUE;
	}
}
