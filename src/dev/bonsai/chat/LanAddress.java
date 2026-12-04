package dev.bonsai.chat;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;

final class LanAddress {
    final Inet4Address address;
    final int prefix;

    private LanAddress(Inet4Address address, int prefix) {
        this.address = address;
        this.prefix = prefix;
    }

    static LanAddress select(Context context, boolean localOnly) throws IOException {
        if (localOnly) return new LanAddress((Inet4Address) InetAddress.getByName("127.0.0.1"), 32);
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        if (manager != null) for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            if (capabilities == null || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    || !(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                         || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            LinkProperties props = manager.getLinkProperties(network);
            if (props == null) continue;
            for (LinkAddress link : props.getLinkAddresses()) {
                InetAddress ip = link.getAddress();
                if (ip instanceof Inet4Address && ip.isSiteLocalAddress() && link.getPrefixLength() > 0) {
                    return new LanAddress((Inet4Address) ip, link.getPrefixLength());
                }
            }
        }
        throw new IOException("Нет локального IPv4 в Wi-Fi или Ethernet. Выберите «Только телефон» или подключитесь к сети.");
    }
}
