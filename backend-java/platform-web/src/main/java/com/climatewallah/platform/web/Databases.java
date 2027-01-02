package com.climatewallah.platform.web;

/**
 * Names of the databases that belong together: cw_&lt;owner&gt;_&lt;kind&gt;_&lt;run&gt;. A preview holds disposable records.
 * A release holds migrated records, and a service opens it only when the deployment names the same run in CW_DATA_RELEASE.
 * A forgotten setting therefore stops the service at the start instead of connecting it to real records.
 */
public final class Databases {
    private static final java.util.regex.Pattern NAME=java.util.regex.Pattern.compile("cw_([a-z]+)_(preview|stage|release)_([a-z0-9_]{1,24})");
    private Databases() {}

    /** The run that this deployment may open, or an empty text. */
    static String release() { return System.getProperty("cw.data.release",java.util.Objects.toString(System.getenv("CW_DATA_RELEASE"),"")); }

    /** Returns the name when this process may read and write that database of this owner. */
    public static String writable(String name,String owner) {
        var part=NAME.matcher(name);
        if (!part.matches() || !part.group(1).equals(owner) || part.group(2).equals("stage")
                || part.group(2).equals("release") && !part.group(3).equals(release()))
            throw new IllegalArgumentException("A preview database, or the release named by CW_DATA_RELEASE, is required");
        return name;
    }

    /** The same rule, and the untouched stage copies of the migration rehearsal for services that only read. */
    public static String readable(String name,String owner) {
        var part=NAME.matcher(name);
        return part.matches() && part.group(1).equals(owner) && part.group(2).equals("stage")?name:writable(name,owner);
    }

    public static boolean staged(String name) { return name.matches("cw_[a-z]+_stage_.*"); }

    /** The database of another owner in the same run. A stage copy has preview neighbors. */
    public static String neighbor(String name,String owner) {
        var part=NAME.matcher(name);
        if (!part.matches()) throw new IllegalArgumentException("Unknown database name");
        return "cw_"+owner+"_"+(part.group(2).equals("stage")?"preview":part.group(2))+"_"+part.group(3);
    }

    /** Mail may reach everyone only in a release, and only when its deployment says so. A test server keeps its list of addresses. */
    static boolean everyone(org.springframework.core.env.Environment env) {
        return !release().isBlank() && "everyone".equals(env.getProperty("CW_MAIL_AUDIENCE",""));
    }
}
