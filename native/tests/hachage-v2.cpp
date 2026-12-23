// Ticket #199, libtorrent correctif 0012 : banc de regression du hachage v2 (SHA-256) du cache disque
// pread. Un seeder et un leecher dans le meme processus, torrent hybride (v1 + v2) de 4 Mio en
// pieces de 32 Kio, recupere par magnet ; le leecher renomme le fichier des que les metadonnees
// arrivent (le renommage est une barriere disque : les ecritures recues pendant ce temps sont
// retenues puis inserees d'un coup dans le cache). Sans 0012, une piece dont le SHA-1 est fait
// mais dont le SHA-256 n'est pas encore range est re-hachee depuis un tampon que l'ecriture sur
// disque a deja libere : un SHA-256 faux, et libtorrent arrete le torrent au dernier bloc
// (« v1 and v2 hashes do not describe the same data »).
// Usage : hachage-v2 <passages> <dossier de travail> <decalage de port>
// Sortie : une ligne par passage ; code 1 si au moins un passage finit sur cette incoherence,
// code 2 si plus d'un passage sur 10 echoue pour une autre raison (delai, connexion).
#include <libtorrent/session.hpp>
#include <libtorrent/session_params.hpp>
#include <libtorrent/settings_pack.hpp>
#include <libtorrent/create_torrent.hpp>
#include <libtorrent/torrent_info.hpp>
#include <libtorrent/add_torrent_params.hpp>
#include <libtorrent/magnet_uri.hpp>
#include <libtorrent/alert_types.hpp>
#include <libtorrent/pread_disk_io.hpp>
#include <libtorrent/load_torrent.hpp>
#include <libtorrent/torrent_status.hpp>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <random>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

namespace fs = std::filesystem;
using namespace std::chrono;

namespace {

std::string hex(lt::sha1_hash const& h)
{
	std::ostringstream o;
	o << h;
	return o.str();
}

// reglages proches de ceux de l'appli (BtSettings) pour le cache disque et les debits
lt::settings_pack reglages(int const port)
{
	lt::settings_pack p;
	p.set_str(lt::settings_pack::listen_interfaces, "127.0.0.1:" + std::to_string(port));
	p.set_bool(lt::settings_pack::enable_dht, false);
	p.set_bool(lt::settings_pack::enable_lsd, false);
	p.set_bool(lt::settings_pack::enable_upnp, false);
	p.set_bool(lt::settings_pack::enable_natpmp, false);
	p.set_bool(lt::settings_pack::enable_outgoing_utp, false);
	p.set_int(lt::settings_pack::aio_threads, 4);
	p.set_int(lt::settings_pack::hashing_threads, 4);
	p.set_int(lt::settings_pack::max_queued_disk_bytes, 4 * 1024 * 1024);
	p.set_int(lt::settings_pack::alert_mask, lt::alert_category::error | lt::alert_category::status);
	p.set_bool(lt::settings_pack::allow_multiple_connections_per_ip, true);
	p.set_bool(lt::settings_pack::prioritize_partial_pieces, true);
	p.set_bool(lt::settings_pack::piece_extent_affinity, true);
	p.set_bool(lt::settings_pack::strict_end_game_mode, true);
	p.set_int(lt::settings_pack::whole_pieces_threshold, 20);
	p.set_int(lt::settings_pack::max_out_request_queue, 1500);
	p.set_int(lt::settings_pack::checking_mem_usage, 256);
	p.set_int(lt::settings_pack::send_buffer_watermark, 1024 * 1024);
	p.set_int(lt::settings_pack::send_buffer_low_watermark, 64 * 1024);
	p.set_int(lt::settings_pack::send_buffer_watermark_factor, 150);
	p.set_bool(lt::settings_pack::auto_sequential, true);
	return p;
}

} // namespace

int main(int argc, char** argv)
{
	int const passages = argc > 1 ? std::atoi(argv[1]) : 100;
	std::string const base = argc > 2 ? argv[2] : "/tmp/hachage-v2";
	int const decalage = argc > 3 ? std::atoi(argv[3]) : 0;
	int incoherences = 0;
	int autres = 0;
	for (int r = 0; r < passages; ++r)
	{
		fs::remove_all(base);
		fs::create_directories(base + "/seed");
		fs::create_directories(base + "/leech");
		{
			std::mt19937 g(3);
			std::vector<char> d(4 * 1024 * 1024);
			for (auto& c : d) c = char(g());
			std::ofstream(base + "/seed/a.bin", std::ios::binary).write(d.data(), std::streamsize(d.size()));
		}
		lt::create_torrent ct(lt::list_files(base + "/seed/a.bin"), 32 * 1024);
		lt::set_piece_hashes(ct, base + "/seed");
		auto const buf = ct.generate_buf();
		lt::add_torrent_params a = lt::load_torrent_buffer(buf);
		auto const ti = a.ti;
		// sous la plage des ports éphémères de Linux (32768-60999)
		int const sp = 20000 + decalage + (r % 400) * 2;
		int const lp = sp + 1;
		lt::session_params ps(reglages(sp));
		ps.disk_io_constructor = lt::pread_disk_io_constructor;
		lt::session_params pl(reglages(lp));
		pl.disk_io_constructor = lt::pread_disk_io_constructor;
		lt::session seed(std::move(ps));
		lt::session leech(std::move(pl));
		a.save_path = base + "/seed";
		auto hs = seed.add_torrent(a);
		for (int i = 0; i < 600 && hs.status().state != lt::torrent_status::seeding; ++i)
			std::this_thread::sleep_for(10ms);
		lt::add_torrent_params m = lt::parse_magnet_uri("magnet:?xt=urn:btih:" + hex(ti->info_hashes().v1));
		m.save_path = base + "/leech";
		m.peers.push_back({boost::asio::ip::make_address("127.0.0.1"), static_cast<unsigned short>(sp)});
		auto hl = leech.add_torrent(m);
		auto const t0 = steady_clock::now();
		std::string erreur;
		bool fini = false;
		while (steady_clock::now() - t0 < 30s)
		{
			std::vector<lt::alert*> va;
			leech.pop_alerts(&va);
			for (auto* al : va)
			{
				if (auto* mr = lt::alert_cast<lt::metadata_received_alert>(al))
					mr->handle.rename_file(lt::file_index_t{0}, "a.bin.!pp");
			}
			auto const st = hl.status();
			if (st.errc) { erreur = st.errc.message(); break; }
			if (st.is_seeding) { fini = true; break; }
			std::this_thread::sleep_for(1ms);
		}
		auto const ms = duration_cast<milliseconds>(steady_clock::now() - t0).count();
		bool const incoherent = erreur.find("do not describe the same data") != std::string::npos;
		if (incoherent) ++incoherences;
		else if (!fini) ++autres;
		std::printf("passage %d : %s %lld ms %s\n", r, fini ? "OK" : (incoherent ? "INCOHERENCE" : "ECHEC")
			, static_cast<long long>(ms), erreur.c_str());
		std::fflush(stdout);
	}
	std::printf("incoherences v1/v2 : %d / %d ; autres echecs (delai, connexion) : %d\n"
		, incoherences, passages, autres);
	if (incoherences > 0) return 1;
	// un banc dont trop de passages échouent pour une autre raison ne teste plus rien
	if (autres * 10 > passages)
	{
		std::printf("trop d'echecs sans rapport avec le hachage : le banc ne teste plus rien\n");
		return 2;
	}
	return 0;
}
