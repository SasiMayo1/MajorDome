package io.jenkins.plugins.majordome.tools.builtin;

import com.cloudbees.plugins.credentials.Credentials;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.CredentialsStore;
import com.cloudbees.plugins.credentials.common.IdCredentials;
import com.cloudbees.plugins.credentials.common.StandardCredentials;
import com.cloudbees.plugins.credentials.common.UsernameCredentials;
import com.cloudbees.plugins.credentials.domains.Domain;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.Item;
import hudson.model.ItemGroup;
import hudson.model.ModelObject;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import java.util.Locale;
import jenkins.model.Jenkins;

/**
 * Which credentials exist, never what they hold: id, kind, description, scope, store and domain, and the
 * user name of username/password credentials. For "which credential does this job need?" and "is there a
 * credential for GitHub?". Administrators only, since even ids and descriptions say a lot.
 */
@Extension
public class ListCredentialsTool extends ReadTool {

    static final int MAX = 200;

    @Override
    public String getName() {
        return "list_credentials";
    }

    @Override
    public String getDescription() {
        return "Administrator view of the credentials stored in Jenkins (or in a folder): id, kind, description,"
                + " scope and domain. Never shows passwords, keys or tokens.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("folder", "Full name of a folder, to list its own credentials instead of the global ones", false)
                .string("contains", "Only credentials whose id or description contains this text", false)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.ADMINISTER);
    }

    @Override
    public String execute(JsonNode args) throws Exception {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        String folder = Args.optString(args, "folder");
        String contains = Args.optString(args, "contains");
        String needle = contains == null ? null : contains.toLowerCase(Locale.ROOT);
        ModelObject context = folder == null || folder.isBlank() ? Jenkins.get() : folder(folder);

        ObjectNode out = Json.object();
        ArrayNode list = out.putArray("credentials");
        int total = 0;
        for (CredentialsStore store : CredentialsProvider.lookupStores(context)) {
            if (store.getContext() != context) {
                continue; // only the stores of this context, not those inherited from above
            }
            for (Domain domain : store.getDomains()) {
                for (Credentials c : store.getCredentials(domain)) {
                    String id = c instanceof IdCredentials ic ? ic.getId() : "";
                    String description = c instanceof StandardCredentials sc ? sc.getDescription() : "";
                    if (needle != null && !(id + " " + description).toLowerCase(Locale.ROOT).contains(needle)) {
                        continue;
                    }
                    total++;
                    if (list.size() >= MAX) {
                        continue;
                    }
                    ObjectNode o = list.addObject();
                    o.put("id", id);
                    o.put("kind", c.getDescriptor().getDisplayName());
                    if (description != null && !description.isEmpty()) {
                        o.put("description", description);
                    }
                    CredentialsScope scope = c.getScope();
                    if (scope != null) {
                        o.put("scope", scope.name());
                    }
                    if (c instanceof UsernameCredentials u) {
                        o.put("username", u.getUsername());
                    }
                    o.put("store", store.getContextDisplayName());
                    o.put("domain", domain.isGlobal() ? "global" : domain.getName());
                }
            }
        }
        out.put("total", total);
        return Json.write(out);
    }

    private static ModelObject folder(String name) throws ToolException {
        Item item = Jenkins.get().getItemByFullName(name.replaceAll("^/+|/+$", ""));
        if (!(item instanceof ItemGroup<?>)) {
            throw new ToolException("Folder '" + name + "' not found or not visible to you.");
        }
        return item;
    }
}
