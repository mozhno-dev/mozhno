package dev.mozhno.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class IpWhitelistTest {

    @Test
    void blankWhitelist_allowsEverything() {
        assertThat(IpWhitelist.isValid(null)).isTrue();
        assertThat(IpWhitelist.isValid("  ")).isTrue();
        assertThat(IpWhitelist.matches(null, "1.2.3.4")).isTrue();
        assertThat(IpWhitelist.matches("", "1.2.3.4")).isTrue();
    }

    @Test
    void exactIpv4_matchesOnlyThatAddress() {
        String whitelist = "10.0.0.1, 192.168.1.10";
        assertThat(IpWhitelist.isValid(whitelist)).isTrue();
        assertThat(IpWhitelist.matches(whitelist, "10.0.0.1")).isTrue();
        assertThat(IpWhitelist.matches(whitelist, "192.168.1.10")).isTrue();
        assertThat(IpWhitelist.matches(whitelist, "10.0.0.2")).isFalse();
    }

    @Test
    void cidrRange_matchesSubnet() {
        assertThat(IpWhitelist.matches("10.0.0.0/8", "10.20.30.40")).isTrue();
        assertThat(IpWhitelist.matches("10.0.0.0/8", "11.0.0.1")).isFalse();
        assertThat(IpWhitelist.matches("192.168.1.0/24", "192.168.1.255")).isTrue();
        assertThat(IpWhitelist.matches("192.168.1.0/24", "192.168.2.1")).isFalse();
    }

    @Test
    void ipv6_matchesExactAndCidr() {
        assertThat(IpWhitelist.matches("::1", "0:0:0:0:0:0:0:1")).isTrue();
        assertThat(IpWhitelist.matches("2001:db8::/32", "2001:db8:1234::5")).isTrue();
        assertThat(IpWhitelist.matches("2001:db8::/32", "2001:db9::1")).isFalse();
    }

    @Test
    void invalidEntries_rejected() {
        assertThat(IpWhitelist.isValid("not-an-ip")).isFalse();
        assertThat(IpWhitelist.isValid("10.0.0.0/33")).isFalse();
        assertThat(IpWhitelist.isValid("10.0.0.0/-1")).isFalse();
        assertThat(IpWhitelist.isValid("999.1.1.1")).isFalse();
        assertThat(IpWhitelist.isValid(",")).isFalse();
        assertThat(IpWhitelist.matches(",", "10.0.0.1")).isFalse();
        assertThat(IpWhitelist.matches("10.0.0.1", "not-an-ip")).isFalse();
    }

    @Test
    void loopbackAndMappedForms_areCanonicalized() {
        assertThat(IpWhitelist.matches("127.0.0.1", "::1")).isTrue();
        assertThat(IpWhitelist.matches("::1", "127.0.0.1")).isTrue();
        assertThat(IpWhitelist.matches("10.0.0.5", "::ffff:10.0.0.5")).isTrue();
        assertThat(IpWhitelist.isValid("::1/128")).isTrue();
        assertThat(IpWhitelist.matches("::1/128", "127.0.0.1")).isTrue();
        assertThat(IpWhitelist.isValid("::ffff:10.0.0.5/128")).isTrue();
        assertThat(IpWhitelist.matches("::ffff:10.0.0.5/128", "10.0.0.5")).isTrue();
        assertThat(IpWhitelist.matches("127.0.0.2/31", "127.0.0.3")).isTrue();
        assertThat(IpWhitelist.matches("127.0.0.2/31", "127.0.0.1")).isFalse();
    }
}
