package com.dsuttz.ocmanager.security;

/** The signed-in member, taken from a verified token. */
public record Member(long playerId, String name, long factionId) {
    public static final String ATTR = "ocMember";
}
