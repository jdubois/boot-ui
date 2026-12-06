package io.github.jdubois.bootui.engine.restapi;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * BootUI's local judgment of whether a literal path segment names an action rather than a resource.
 *
 * <p>The judgment never leaves the machine. It keeps the historical word list ({@link RestApiRuleHelp#isVerbSegment})
 * and adds three signals:</p>
 * <ul>
 *   <li>Compound segments are split on {@code _}, {@code -}, {@code .}, {@code ~} and camelCase boundaries, and their
 *       leading word is judged ({@code mark_uncollectible}, {@code force-cancel}, {@code markAsPaid}).</li>
 *   <li>Words that are almost never resource names ({@link #ACTIONS}) are actions wherever they lead a segment, except
 *       a compound ending in a plural or a noun head ({@code cancel-reasons}, {@code delete-request}), which needs the
 *       action shape below.</li>
 *   <li>Words that are also common nouns ({@link #AMBIGUOUS}: {@code send}, {@code post}, {@code archive}) are actions
 *       only in the controller-action route shape: the final segment of a POST, PUT or PATCH route that addresses one
 *       resource, such as {@code POST /invoices/{id}/send}. A final verb-object compound sent by POST, such as
 *       {@code POST /payment_records/report_payment}, is an action too. DELETE removes the addressed resource, so it
 *       never makes a segment an action. The shape alone never makes an unknown word an action.</li>
 * </ul>
 * <p>User-configured {@link RestApiActionVocabulary} words apply first, ignored words before action words.</p>
 */
final class RestApiSegmentJudge {

    /** Method label used when a handler declares no HTTP method and therefore matches any. */
    static final String ANY_METHOD = "ANY";

    static final Set<String> ACTIONS = Set.of(
            "accept",
            "activate",
            "add",
            "approve",
            "assign",
            "attach",
            "authorize",
            "calculate",
            "cancel",
            "capture",
            "clone",
            "compute",
            "confirm",
            "create",
            "deactivate",
            "decline",
            "decrement",
            "delete",
            "detach",
            "disable",
            "disconnect",
            "dismiss",
            "duplicate",
            "edit",
            "enable",
            "execute",
            "expire",
            "fetch",
            "finalize",
            "find",
            "force",
            "generate",
            "get",
            "increment",
            "insert",
            "invalidate",
            "mark",
            "migrate",
            "modify",
            "reactivate",
            "recalculate",
            "reconcile",
            "regenerate",
            "reject",
            "remove",
            "reopen",
            "reprocess",
            "rerun",
            "resend",
            "resubmit",
            "resolve",
            "retry",
            "reverse",
            "revoke",
            "rollback",
            "rotate",
            "save",
            "submit",
            "succeed",
            "suspend",
            "terminate",
            "toggle",
            "trigger",
            "unarchive",
            "unassign",
            "uninstall",
            "unlink",
            "unlock",
            "unpublish",
            "unsubscribe",
            "update",
            "upsert",
            "validate",
            "verify",
            "void");

    static final Set<String> AMBIGUOUS = Set.of(
            "advance",
            "apply",
            "archive",
            "block",
            "charge",
            "check",
            "close",
            "complete",
            "connect",
            "copy",
            "credit",
            "debit",
            "deliver",
            "deploy",
            "download",
            "export",
            "fail",
            "follow",
            "fork",
            "freeze",
            "fund",
            "import",
            "install",
            "lock",
            "merge",
            "move",
            "open",
            "patch",
            "pause",
            "pay",
            "post",
            "preview",
            "process",
            "publish",
            "put",
            "read",
            "redeem",
            "refresh",
            "refund",
            "register",
            "release",
            "rename",
            "renew",
            "reorder",
            "replace",
            "report",
            "request",
            "reset",
            "restart",
            "restore",
            "resume",
            "return",
            "review",
            "run",
            "schedule",
            "search",
            "send",
            "share",
            "start",
            "stop",
            "subscribe",
            "sync",
            "test",
            "transfer",
            "unblock",
            "unfollow",
            "unfreeze",
            "upload");

    /** Whole segments that read as nouns even though they start with an action word. */
    private static final Set<String> NOUN_SEGMENTS = Set.of("add-ons", "add_ons", "addons", "get-started");

    /**
     * Final words that make a compound a noun phrase ({@code delete-request}, {@code update-status}) unless the route
     * has the action shape.
     */
    static final Set<String> NOUN_HEADS = Set.of(
            "config",
            "configuration",
            "count",
            "date",
            "details",
            "history",
            "info",
            "job",
            "limit",
            "link",
            "log",
            "mode",
            "option",
            "policy",
            "preview",
            "reason",
            "record",
            "report",
            "request",
            "result",
            "rule",
            "settings",
            "status",
            "summary",
            "task",
            "template",
            "token",
            "type",
            "url",
            "window");

    private static final Set<String> ACTION_METHODS = Set.of("POST", "PUT", "PATCH");

    private RestApiSegmentJudge() {}

    /**
     * Whether the literal segment at {@code index} of {@code segments} names an action for a request with
     * {@code method} (upper case, or {@link #ANY_METHOD}).
     */
    static boolean isAction(String method, List<String> segments, int index, RestApiActionVocabulary vocabulary) {
        String segment = segments.get(index);
        Boolean configured = configured(segment, vocabulary);
        if (configured != null) {
            return configured;
        }
        if (RestApiRuleHelp.isVerbSegment(segment)) {
            return true;
        }
        String lower = segment.toLowerCase(Locale.ROOT);
        if (NOUN_SEGMENTS.contains(lower)) {
            return false;
        }
        List<String> words = words(segment);
        if (words.isEmpty()) {
            return false;
        }
        String lead = words.get(0);
        if (ACTIONS.contains(lead)) {
            return words.size() == 1 || !nounHeaded(words) || actionShaped(method, segments, index);
        }
        if (!AMBIGUOUS.contains(lead)) {
            return false;
        }
        return actionShaped(method, segments, index) || verbObject(method, segments, index, words);
    }

    /**
     * A final compound sent by POST whose leading word is a verb and whose last word is a singular, non-head noun,
     * such as {@code report_payment} or {@code process-payment}.
     */
    private static boolean verbObject(String method, List<String> segments, int index, List<String> words) {
        return "POST".equals(method) && index == segments.size() - 1 && words.size() > 1 && !nounHeaded(words);
    }

    private static boolean nounHeaded(List<String> words) {
        String last = words.get(words.size() - 1);
        return looksPlural(last) || NOUN_HEADS.contains(last);
    }

    /**
     * The user-configured judgment for {@code segment}: {@code false} for an ignored word, {@code true} for an extra
     * action word, or {@code null} when neither list decides.
     */
    static Boolean configured(String segment, RestApiActionVocabulary vocabulary) {
        if (vocabulary.extraActionWords().isEmpty() && vocabulary.ignoredWords().isEmpty()) {
            return null;
        }
        String lower = segment.toLowerCase(Locale.ROOT);
        List<String> words = words(segment);
        String lead = words.isEmpty() ? lower : words.get(0);
        if (vocabulary.ignoredWords().contains(lower)
                || vocabulary.ignoredWords().contains(lead)) {
            return false;
        }
        if (vocabulary.extraActionWords().contains(lower)
                || vocabulary.extraActionWords().contains(lead)) {
            return true;
        }
        return null;
    }

    /** Lower-case words of {@code segment}, split on separators and camelCase boundaries. */
    static List<String> words(String segment) {
        List<String> words = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < segment.length(); i++) {
            char ch = segment.charAt(i);
            if (ch == '_' || ch == '-' || ch == '.' || ch == '~' || Character.isWhitespace(ch)) {
                flush(current, words);
                continue;
            }
            if (Character.isUpperCase(ch) && i > 0) {
                char previous = segment.charAt(i - 1);
                boolean nextLower = i + 1 < segment.length() && Character.isLowerCase(segment.charAt(i + 1));
                if (Character.isLowerCase(previous)
                        || Character.isDigit(previous)
                        || (Character.isUpperCase(previous) && nextLower)) {
                    flush(current, words);
                }
            }
            current.append(Character.toLowerCase(ch));
        }
        flush(current, words);
        return words;
    }

    private static void flush(StringBuilder current, List<String> words) {
        if (!current.isEmpty()) {
            words.add(current.toString());
            current.setLength(0);
        }
    }

    private static boolean looksPlural(String word) {
        return word.length() > 3 && word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("us");
    }

    /**
     * The controller-action route shape: the segment ends a POST, PUT or PATCH route and acts on one addressed
     * resource, either
     * directly after a path variable ({@code POST /invoices/{id}/send}) or, for POST, anywhere below one
     * ({@code POST /cards/{id}/shipping/deliver}).
     */
    static boolean actionShaped(String method, List<String> segments, int index) {
        if (index != segments.size() - 1 || index == 0 || !ACTION_METHODS.contains(method)) {
            return false;
        }
        if (RestApiRuleHelp.isVariable(segments.get(index - 1))) {
            return true;
        }
        if (!"POST".equals(method)) {
            return false;
        }
        for (int i = 0; i < index - 1; i++) {
            if (RestApiRuleHelp.isVariable(segments.get(i))) {
                return true;
            }
        }
        return false;
    }
}
