/*
 *
 * APRSPacketSuite
 * Copyright (c) 2026 John Rokicki KC1VMZ
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public
 * License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with this program. If not, see
 * https://www.gnu.org/licenses/.
 *
 * http://www.kc1vmz.com
 */
package com.kc1vmz.aprs.suite;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class PacketSuiteApplication {
    public static void main(String[] args) {
        SpringApplication.run(PacketSuiteApplication.class, args);
    }

    @Bean
    OpenAPI packetSuiteOpenApi(@Value("${suite.info.version}") String version,
                               @Value("${suite.info.author}") String author,
                               @Value("${suite.info.website}") String website,
                               @Value("${suite.info.license-type}") String license,
                               @Value("${suite.info.license-url}") String licenseUrl) {
        return new OpenAPI().info(new Info()
                .title("APRS Packet Suite REST API")
                .version(version)
                .description("Manage packet fixtures, stations, suites, and expectations, and run APRS client tests.")
                .contact(new Contact().name(author).url(website))
                .license(new License().name(license).url(licenseUrl)));
    }
}
