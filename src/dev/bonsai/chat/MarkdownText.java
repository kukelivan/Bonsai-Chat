package dev.bonsai.chat;

import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.view.View;
import android.text.style.BackgroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.QuoteSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.URLSpan;

import org.commonmark.ext.gfm.strikethrough.Strikethrough;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.*;
import org.commonmark.node.*;
import org.commonmark.parser.Parser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

final class MarkdownText {
    private static final int CODE_BACKGROUND = Color.rgb(17, 24, 22);
    private static final int QUOTE_COLOR = Color.rgb(174, 231, 154);
    private static final Parser PARSER = Parser.builder()
            .extensions(Arrays.asList(TablesExtension.create(),
                    StrikethroughExtension.create()))
            .build();

    static CharSequence render(String source) {
        return render(source, null);
    }

    static CharSequence render(String source, Consumer<String> copyCode) {
        try {
            SpannableStringBuilder text = new SpannableStringBuilder();
            children(PARSER.parse(source), text, 0, copyCode);
            while (text.length() > 0 && text.charAt(text.length() - 1) == '\n') {
                text.delete(text.length() - 1, text.length());
            }
            return text;
        } catch (IllegalArgumentException ex) {
            return source;
        }
    }

    private static void children(Node node, SpannableStringBuilder text, int depth,
                               Consumer<String> copyCode) {
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            append(child, text, depth, copyCode);
        }
    }

    private static void append(Node node, SpannableStringBuilder text, int depth,
                               Consumer<String> copyCode) {
        int start = text.length();
        if (node instanceof Text) {
            text.append(((Text) node).getLiteral());
        } else if (node instanceof Code) {
            String literal = ((Code) node).getLiteral();
            text.append(literal);
            code(text, start);
            if (copyCode != null && !insideLink(node)) {
                span(text, start, new CopyCodeSpan(copyCode, literal));
            }
        } else if (node instanceof FencedCodeBlock || node instanceof IndentedCodeBlock) {
            String literal = node instanceof FencedCodeBlock ? ((FencedCodeBlock) node).getLiteral()
                    : ((IndentedCodeBlock) node).getLiteral();
            if (copyCode != null && !literal.isEmpty()) {
                gap(text, 1);
                int action = text.length();
                text.append("Копировать код");
                span(text, action, new CopyCodeSpan(copyCode, literal));
                text.append('\n');
                start = text.length();
            }
            text.append(literal.endsWith("\n") ? literal.substring(0, literal.length() - 1) : literal);
            code(text, start);
            gap(text, 2);
        } else if (node instanceof ListBlock) {
            appendList((ListBlock) node, text, depth, copyCode);
        } else if (node instanceof TableBlock) {
            appendTable(node, text, depth, copyCode);
        } else if (node instanceof ThematicBreak) {
            text.append("────────");
            gap(text, 2);
        } else if (node instanceof SoftLineBreak) {
            text.append(' ');
        } else if (node instanceof HardLineBreak) {
            text.append('\n');
        } else if (node instanceof HtmlInline || node instanceof HtmlBlock) {
            text.append(node instanceof HtmlInline ? ((HtmlInline) node).getLiteral()
                    : ((HtmlBlock) node).getLiteral());
        } else {
            children(node, text, depth, copyCode);
            if (node instanceof Heading) {
                span(text, start, new StyleSpan(Typeface.BOLD));
                span(text, start, new RelativeSizeSpan(Math.max(1.05f, 1.53f - .09f * ((Heading) node).getLevel())));
                gap(text, 2);
            } else if (node instanceof Paragraph) {
                gap(text, node.getParent() instanceof ListItem ? 1 : 2);
            } else if (node instanceof StrongEmphasis) {
                span(text, start, new StyleSpan(Typeface.BOLD));
            } else if (node instanceof Emphasis) {
                span(text, start, new StyleSpan(Typeface.ITALIC));
            } else if (node instanceof Strikethrough) {
                span(text, start, new StrikethroughSpan());
            } else if (node instanceof BlockQuote) {
                span(text, start, new QuoteSpan(QUOTE_COLOR));
                gap(text, 2);
            } else if (node instanceof Link) {
                String url = ((Link) node).getDestination();
                String scheme = Uri.parse(url).getScheme();
                if ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme)) {
                    span(text, start, new URLSpan(url));
                }
            }
        }
    }

    private static void appendList(ListBlock list, SpannableStringBuilder text, int depth,
                               Consumer<String> copyCode) {
        boolean ordered = list instanceof OrderedList;
        int number = ordered ? ((OrderedList) list).getStartNumber() : 0;
        for (Node item = list.getFirstChild(); item != null; item = item.getNext()) {
            gap(text, 1);
            int start = text.length();
            text.append(ordered ? number++ + ". " : "• ");
            for (Node block = item.getFirstChild(); block != null; block = block.getNext()) {
                int blockStart = text.length();
                append(block, text, depth + 1, copyCode);
                if (!(block instanceof ListBlock)) {
                    span(text, block == item.getFirstChild() ? start : blockStart,
                            new LeadingMarginSpan.Standard(depth * 18, depth * 18 + 20));
                }
            }
            gap(text, 1);
        }
        if (depth == 0) gap(text, 2);
    }

    private static void appendTable(Node table, SpannableStringBuilder text, int depth,
                               Consumer<String> copyCode) {
        List<List<CharSequence>> rows = new ArrayList<>();
        List<Integer> widths = new ArrayList<>();
        for (Node group = table.getFirstChild(); group != null; group = group.getNext()) {
            for (Node row = group.getFirstChild(); row != null; row = row.getNext()) {
                List<CharSequence> cells = new ArrayList<>();
                for (Node cell = row.getFirstChild(); cell != null; cell = cell.getNext()) {
                    SpannableStringBuilder value = new SpannableStringBuilder();
                    children(cell, value, depth, copyCode);
                    int column = cells.size();
                    if (column == widths.size()) widths.add(0);
                    widths.set(column, Math.min(20, Math.max(widths.get(column), value.length())));
                    if (group instanceof TableHead) span(value, 0, new StyleSpan(Typeface.BOLD));
                    cells.add(value);
                }
                rows.add(cells);
            }
        }
        int start = text.length();
        for (List<CharSequence> row : rows) {
            for (int i = 0; i < row.size(); i++) {
                CharSequence value = row.get(i);
                text.append(value);
                if (i + 1 == row.size()) continue;
                for (int padding = value.length(); padding < widths.get(i); padding++) text.append(' ');
                text.append("  │  ");
            }
            text.append('\n');
        }
        span(text, start, new TypefaceSpan("monospace"));
        gap(text, 2);
    }

    private static boolean insideLink(Node node) {
        for (Node ancestor = node.getParent(); ancestor != null; ancestor = ancestor.getParent()) {
            if (ancestor instanceof Link) return true;
        }
        return false;
    }

    private static final class CopyCodeSpan extends ClickableSpan {
        private final Consumer<String> copy;
        private final String literal;

        CopyCodeSpan(Consumer<String> copy, String literal) {
            this.copy = copy;
            this.literal = literal;
        }

        @Override public void onClick(View view) {
            copy.accept(literal);
        }

        @Override public void updateDrawState(TextPaint paint) {
            paint.setColor(QUOTE_COLOR);
            paint.setUnderlineText(true);
        }
    }

    private static void code(SpannableStringBuilder text, int start) {
        span(text, start, new TypefaceSpan("monospace"));
        span(text, start, new BackgroundColorSpan(CODE_BACKGROUND));
    }

    private static void gap(SpannableStringBuilder text, int count) {
        if (text.length() == 0) return;
        int end = text.length() - 1;
        while (end >= 0 && text.charAt(end) == '\n' && count > 0) {
            end--;
            count--;
        }
        while (count-- > 0) text.append('\n');
    }

    private static void span(SpannableStringBuilder text, int start, Object style) {
        if (start < text.length()) text.setSpan(style, start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
}
