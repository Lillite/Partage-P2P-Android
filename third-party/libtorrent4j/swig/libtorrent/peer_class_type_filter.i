namespace libtorrent {

struct peer_class_type_filter
{
    peer_class_type_filter();

    enum socket_type_t : std::uint8_t
    {
        // these match the socket types from socket_type.hpp
        // shifted one down
        tcp_socket = 0,
        utp_socket,
        ssl_tcp_socket,
        ssl_utp_socket,
        i2p_socket,
        num_socket_types
    };

    //void add(socket_type_t const st, peer_class_t const peer_class);
    //void remove(socket_type_t const st, peer_class_t const peer_class);
    //void disallow(socket_type_t const st, peer_class_t const peer_class);
    //void allow(socket_type_t const st, peer_class_t const peer_class);

    std::uint32_t apply(socket_type_t const st, std::uint32_t peer_class_mask);

};

// Partage P2P lot 3b (LD-11): the peer class of a socket type, by number.
%extend peer_class_type_filter {
    void add_ex(socket_type_t const st, int peer_class)
    {
        $self->add(st, libtorrent::peer_class_t{static_cast<std::uint32_t>(peer_class)});
    }

    void remove_ex(socket_type_t const st, int peer_class)
    {
        $self->remove(st, libtorrent::peer_class_t{static_cast<std::uint32_t>(peer_class)});
    }
}

}
