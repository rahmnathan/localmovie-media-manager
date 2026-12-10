package com.github.rahmnathan.localmovie.geo;

import com.maxmind.geoip2.DatabaseReader;
import com.maxmind.geoip2.model.CityResponse;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Looks up the approximate location (city level) of a public IP address in a local .mmdb database.
 * In production the database is DB-IP "IP to City Lite" (CC BY 4.0), downloaded into the pod by an
 * init container (see helm/localmovies/templates/deployment.yaml). If the file is missing or
 * unreadable, lookups return empty and nothing else is affected.
 */
@Slf4j
@Service
public class GeoLocationService {
    private static final Pattern IP_LITERAL = Pattern.compile("^[0-9A-Fa-f:.]+$");

    private final Path databasePath;
    private volatile DatabaseReader reader;
    private volatile FileTime loadedModifiedTime;

    public GeoLocationService(@Value("${localmovies.geoip.database-path:/geoip/dbip-city-lite.mmdb}") String databasePath) {
        this.databasePath = Path.of(databasePath);
    }

    public Optional<GeoLocation> lookup(String ip) {
        if (StringUtils.isBlank(ip) || !IP_LITERAL.matcher(ip.trim()).matches()) {
            return Optional.empty();
        }

        try {
            // An IP literal never triggers a DNS lookup; the pattern above rules out host names
            InetAddress address = InetAddress.getByName(ip.trim());
            if (!isPublic(address)) {
                return Optional.empty();
            }

            DatabaseReader currentReader = currentReader();
            if (currentReader == null) {
                return Optional.empty();
            }

            return currentReader.tryCity(address).map(GeoLocationService::toGeoLocation);
        } catch (Exception e) {
            log.debug("GeoIP lookup failed for {}", ip, e);
            return Optional.empty();
        }
    }

    private static GeoLocation toGeoLocation(CityResponse response) {
        return new GeoLocation(
                response.getCity().getName(),
                response.getMostSpecificSubdivision().getName(),
                response.getCountry().getName(),
                response.getLocation().getLatitude(),
                response.getLocation().getLongitude());
    }

    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (address instanceof Inet6Address) {
            // Unique local addresses fc00::/7
            return (bytes[0] & 0xFE) != 0xFC;
        }
        // Carrier-grade NAT 100.64.0.0/10
        return !((bytes[0] & 0xFF) == 100 && (bytes[1] & 0xC0) == 64);
    }

    /** Opens the database on first use and reopens it if the file has been replaced. */
    private DatabaseReader currentReader() {
        try {
            if (!Files.isRegularFile(databasePath)) {
                return null;
            }
            FileTime modified = Files.getLastModifiedTime(databasePath);
            if (reader == null || !modified.equals(loadedModifiedTime)) {
                synchronized (this) {
                    if (reader == null || !modified.equals(loadedModifiedTime)) {
                        DatabaseReader previous = reader;
                        reader = new DatabaseReader.Builder(databasePath.toFile()).build();
                        loadedModifiedTime = modified;
                        log.info("Loaded GeoIP database {} ({})", databasePath, reader.getMetadata().getDatabaseType());
                        if (previous != null) {
                            previous.close();
                        }
                    }
                }
            }
            return reader;
        } catch (IOException e) {
            log.warn("Unable to open GeoIP database {}", databasePath, e);
            return null;
        }
    }
}
