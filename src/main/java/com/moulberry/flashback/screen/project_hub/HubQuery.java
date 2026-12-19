package com.moulberry.flashback.screen.project_hub;

import com.moulberry.flashback.project.ItemTags;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What was typed into a search field. Words are looked for in names and tags, all of them must be found.
 * A word that starts with {@code #} is looked for in tags only, from their beginning.
 */
record HubQuery(String text, List<String> words, List<String> tags) {
    static final HubQuery EMPTY = new HubQuery("", List.of(), List.of());

    static HubQuery parse(String raw) {
        String text = raw.trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            return EMPTY;
        }
        List<String> words = new ArrayList<>();
        List<String> tags = new ArrayList<>();
        for (String word : text.split("\\s+")) {
            if (word.startsWith("#")) {
                String tag = ItemTags.clean(word);
                if (tag != null) tags.add(tag);
            } else {
                words.add(word);
            }
        }
        return new HubQuery(text, words, tags);
    }

    boolean isEmpty() {
        return this.words.isEmpty() && this.tags.isEmpty();
    }

    /** The words without the tags: what a group's name is compared with. */
    String plainText() {
        return this.tags.isEmpty() ? this.text : String.join(" ", this.words);
    }

    boolean hasTag(String tag) {
        return this.tags.contains(tag);
    }

    /** {@code searchText} in lower case. */
    boolean matches(String searchText, List<String> itemTags) {
        for (String word : this.words) {
            if (!searchText.contains(word) && itemTags.stream().noneMatch(tag -> tag.contains(word))) {
                return false;
            }
        }
        for (String wanted : this.tags) {
            if (itemTags.stream().noneMatch(tag -> tag.startsWith(wanted))) {
                return false;
            }
        }
        return true;
    }

    /** The search text with {@code #tag} added, or taken out when it is already there. */
    static String toggleTag(String raw, String tag) {
        List<String> kept = new ArrayList<>();
        boolean found = false;
        for (String word : raw.trim().split("\\s+")) {
            if (word.isEmpty()) continue;
            if (word.startsWith("#") && tag.equals(ItemTags.clean(word))) {
                found = true;
            } else {
                kept.add(word);
            }
        }
        if (!found) kept.add("#" + tag);
        return String.join(" ", kept);
    }
}
