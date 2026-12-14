package com.marketai.card.benefits.fetch;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** DNS lookup, behind an interface so tests can say what a name resolves to. */
@FunctionalInterface
public interface HostResolver {
    InetAddress[] resolve(String host) throws UnknownHostException;

    HostResolver SYSTEM = InetAddress::getAllByName;
}
