package org.dkf.jed2k;

public enum ClientSoftware {
    SO_EMULE(0),
    SO_CDONKEY(1),
    SO_LXMULE(2),
    SO_AMULE(3),
    SO_SHAREAZA(4),
    SO_EMULEPLUS(5),
    SO_HYDRANODE(6),
    SO_NEW2_MLDONKEY(0x0a),
    SO_LPHANT(0x14),
    SO_NEW2_SHAREAZA(0x28),
    SO_EDONKEYHYBRID(0x32),
    SO_EDONKEY(0x33),
    SO_MLDONKEY(0x34),
    SO_OLDEMULE(0x35),
    SO_UNKNOWN(0x36),
    SO_NEW_SHAREAZA(0x44),
    SO_NEW_MLDONKEY(0x98),
    SO_LIBED2K(0x99),
    SO_QMULE(0xA0),
    SO_COMPAT_UNK(0xFF);

    public final int value;

    private ClientSoftware(int value) {
        this.value = value;
    }

    /**
     * Name and version of a client from its hello, as eMule's CUpDownClient::InitClientSoftwareVersion
     * does: CT_EMULE_VERSION when present (compatible client id and version bits), else the
     * marks eMule and MLDonkey leave in their user hash, else plain eDonkey.
     */
    public static String describe(int emuleVersion, int ed2kVersion, byte[] userHash, String mod) {
        String base;
        if (emuleVersion >= 0) {
            int compat = (emuleVersion >>> 24) & 0xFF;
            int major = (emuleVersion >>> 17) & 0x7F;
            int minor = (emuleVersion >>> 10) & 0x7F;
            int update = (emuleVersion >>> 7) & 0x07;
            String name;
            switch (compat) {
                case 0: name = "eMule"; break;
                case 1: name = "cDonkey"; break;
                case 2: name = "xMule"; break;
                case 3: name = "aMule"; break;
                case 4: case 0x28: case 0x44: name = "Shareaza"; break;
                case 5: name = "eMule Plus"; break;
                case 6: name = "Hydranode"; break;
                case 0x0A: case 0x34: case 0x98: name = "MLDonkey"; break;
                case 0x14: name = "lphant"; break;
                case 0x99: name = "libed2k"; break;
                case 0xA0: name = "qMule"; break;
                default: name = "client " + compat; break;
            }
            if (compat == 0 || compat == 1) {
                // eMule writes v0.50a: the update as a letter
                base = name + " v" + major + "." + (minor < 10 ? "0" : "") + minor + (char) ('a' + update);
            } else {
                base = name + " " + major + "." + minor + "." + update;
            }
        } else if (userHash != null && userHash.length == 16 && userHash[5] == 14 && userHash[14] == 111) {
            base = "eMule (ancien)";
        } else if (userHash != null && userHash.length == 16 && userHash[5] == 'M' && userHash[14] == 'L') {
            base = "MLDonkey";
        } else {
            base = ed2kVersion > 0 ? "eDonkey v" + ed2kVersion : "eDonkey";
        }
        return mod != null && !mod.isEmpty() ? base + " [" + mod + "]" : base;
    }
}
