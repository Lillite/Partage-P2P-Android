// Datagrammes SAM du routeur I2P intégré (correctif i2pd 0003) : avec sam.singlethread=false, chaque
// destination a son propre fil d'exécution, et seul ce fil peut envoyer par elle. Compilé avec
// ThreadSanitizer par fils-i2pd.sh : un envoi depuis le fil du pont SAM y est signalé. Aucun réseau :
// le routeur n'a aucun autre routeur à joindre et ne s'amorce pas.
// Arrête aussi le routeur pendant que des datagrammes attendent encore.
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <thread>
#include <vector>
#include <poll.h>
#include <boost/asio.hpp>
#include "Daemon.h"

using namespace std::chrono_literals;
using boost::asio::ip::tcp;
using boost::asio::ip::udp;

// un port libre, pour que deux passages en même temps ne se gênent pas
template<typename Protocol>
static uint16_t FreePort ()
{
	boost::asio::io_context io;
	typename Protocol::socket s (io, typename Protocol::endpoint (boost::asio::ip::make_address ("127.0.0.1"), 0));
	return s.local_endpoint ().port ();
}

// échec : sortir tout de suite, sans détruire un routeur encore en marche
[[noreturn]] static void Fail (const char * why, int code)
{
	std::printf ("%s\n", why);
	std::fflush (stdout);
	std::_Exit (code);
}

int main (int argc, char * argv[])
{
	if (argc < 2) return 2;
	const std::string dir = argv[1];
	const uint16_t port = FreePort<tcp> (), portUdp = FreePort<udp> (), portBack = FreePort<udp> ();
	std::vector<std::string> args = { "i2pd", "--datadir=" + dir, "--log=file", "--logfile=" + dir + "/i2pd.log",
		"--loglevel=error", "--sam.enabled=true", "--sam.address=127.0.0.1", "--sam.port=" + std::to_string (port),
		"--sam.portudp=" + std::to_string (portUdp), "--sam.singlethread=false", "--httpproxy.enabled=false",
		"--socksproxy.enabled=false", "--http.enabled=false", "--bob.enabled=false", "--i2cp.enabled=false",
		"--i2pcontrol.enabled=false", "--upnp.enabled=false", "--netid=99", "--notransit", "--reseed.threshold=0",
		"--reseed.file=" + dir + "/aucun.su3" };
	std::vector<char *> a;
	for (auto& s: args) a.push_back (s.data ());
	a.push_back (nullptr);
	auto& daemon = Daemon;
	daemon.setDataDir (dir);
	if (!daemon.init ((int)args.size (), a.data ()) || !daemon.start ()) return 3;

	boost::asio::io_context io;
	boost::system::error_code ec;
	auto say = [&](tcp::socket& s, const std::string& line) { boost::asio::write (s, boost::asio::buffer (line + "\n")); };
	auto answer = [&](tcp::socket& s)
	{
		boost::asio::streambuf in;
		const auto n = boost::asio::read_until (s, in, '\n');
		return std::string (static_cast<const char *> (in.data ().data ()), n);
	};
	auto open = [&](tcp::socket& s)
	{
		for (int i = 0; i < 100; i++)
		{
			s.connect ({ boost::asio::ip::make_address ("127.0.0.1"), port }, ec);
			if (!ec) break;
			s.close ();
			std::this_thread::sleep_for (100ms);
		}
		if (ec) return false;
		say (s, "HELLO VERSION MIN=3.1 MAX=3.3");
		return answer (s).find ("RESULT=OK") != std::string::npos;
	};
	const std::string create = "SESSION CREATE STYLE=DATAGRAM ID=essai DESTINATION=TRANSIENT SIGNATURE_TYPE=7 PORT="
		+ std::to_string (portBack) + " HOST=127.0.0.1";
	// i2pd refuse une seconde session du même nom : preuve que la première existe bien
	auto exists = [&]
	{
		tcp::socket other (io);
		if (!open (other)) return false;
		say (other, create);
		return answer (other).find ("DUPLICATED_ID") != std::string::npos;
	};
	tcp::socket control (io);
	if (!open (control)) Fail ("le pont SAM ne répond pas", 4);
	// la réponse n'arrive qu'une fois les tunnels prêts (jamais ici) ; la session existe aussitôt
	say (control, create);
	std::this_thread::sleep_for (3s);
	if (!exists ()) Fail ("la session SAM n'existe pas", 5);

	udp::socket out (io, udp::v4 ());
	const udp::endpoint bridge (boost::asio::ip::make_address ("127.0.0.1"), portUdp);
	const std::string abc = "abcdefghijklmnopqrstuvwxyz234567";
	int sent = 0;
	for (int i = 0; i < 2000; i++)
	{
		std::string host;
		for (int k = 0; k < 51; k++) host += abc[(i % 20 + k * 7) % 32];
		const std::string d = "3.0 essai " + host + "a.b32.i2p\n" + std::string (200, 'x');
		if (out.send_to (boost::asio::buffer (d), bridge, 0, ec) == d.size ()) sent++;
		if (i % 20 == 19) std::this_thread::sleep_for (5ms);
	}
	if (!exists ()) Fail ("la session SAM n'existe pas", 5);
	// le routeur s'arrête pendant que le pont reçoit encore, et pendant que les clients du pont ferment
	// leurs connexions (correctif i2pd 0004) : c'est ce que fait l'appli quand elle arrête BitTorrent
	std::vector<tcp::socket> clients;
	auto client = [&](const std::string& line) -> tcp::socket&
	{
		clients.emplace_back (io);
		if (!open (clients.back ())) Fail ("le pont SAM ne répond pas", 4);
		say (clients.back (), line);
		return clients.back ();
	};
	for (int i = 0; i < 4; i++)
		client ("SESSION CREATE STYLE=STREAM ID=client" + std::to_string (i) + " DESTINATION=TRANSIENT SIGNATURE_TYPE=7");
	std::this_thread::sleep_for (1s);
	// chacune attend une connexion : le pont lit donc leur fermeture
	for (int i = 0; i < 160; i++)
		if (answer (client ("STREAM ACCEPT ID=client" + std::to_string (i % 4))).find ("RESULT=OK") == std::string::npos)
			Fail ("le pont SAM refuse une attente de connexion", 6);
	std::atomic<bool> stop { false };
	std::thread more ([&]
	{
		const std::string d = "3.0 essai " + std::string (51, 'b') + "a.b32.i2p\n" + std::string (200, 'x');
		boost::system::error_code e;
		while (!stop) out.send_to (boost::asio::buffer (d), bridge, 0, e);
	});
	std::this_thread::sleep_for (200ms);
	// dès que le pont ferme la première connexion, les clients ferment toutes les leurs
	std::thread leave ([&]
	{
		std::vector<pollfd> fds;
		for (auto& c: clients) fds.push_back ({ c.native_handle (), POLLRDHUP, 0 });
		::poll (fds.data (), fds.size (), 60000);
		for (auto& c: clients)
		{
			boost::system::error_code e;
			c.close (e);
		}
	});
	daemon.stop ();
	leave.join ();
	stop = true;
	more.join ();
	std::printf ("datagrammes : %d\n", sent);
	return 0;
}
