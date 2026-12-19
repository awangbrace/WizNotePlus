//
// Created by pikachu on 2/16/2022.
//

#include "WizFileExporter.h"

#include <QFile>
#include <QFileInfo>
#include <QTextDocument>
#include <QDir>
#include <QDebug>
#include <quazip/JlCompress.h>

#include "database/WizDatabase.h"
#include "database/WizDatabaseManager.h"
#include "share/WizMisc.h"
#include "share/jsoncpp/json/json.h"
#include "share/WizObject.h"
#include "gumbo-parser/src/gumbo.h"

#define GUIDLEN 38

namespace {

QString decodeHtmlTextRaw(const char *text)
{
    if (!text)
        return QString();
    QString result = QString::fromUtf8(text);
    result.remove(QChar(0xFEFF));
    return result;
}

QString decodeHtmlText(const char *text)
{
    QString result = decodeHtmlTextRaw(text);
    result.replace(QChar(0x00A0), QLatin1Char(' '));
    return result;
}

bool isAsciiHtmlWhitespace(QChar ch)
{
    const ushort code = ch.unicode();
    return code == ' ' || code == '\t' || code == '\n' || code == '\r' || code == '\f';
}

bool endsWithNewline(const QString &text)
{
    return !text.isEmpty() && text.at(text.size() - 1) == QLatin1Char('\n');
}

const GumboVector *nodeChildren(const GumboNode *node)
{
    if (!node)
        return nullptr;
    if (node->type == GUMBO_NODE_DOCUMENT)
        return &node->v.document.children;
    if (node->type == GUMBO_NODE_ELEMENT)
        return &node->v.element.children;
    return nullptr;
}

QString elementTagName(const GumboNode *node)
{
    if (!node || node->type != GUMBO_NODE_ELEMENT)
        return QString();
    const GumboElement &element = node->v.element;
    if (element.tag != GUMBO_TAG_UNKNOWN)
        return QString::fromUtf8(gumbo_normalized_tagname(element.tag));

    const GumboStringPiece &original = element.original_tag;
    if (!original.data || original.length <= 1)
        return QString();
    const int length = static_cast<int>(original.length);
    int end = 1; // skip '<'
    while (end < length) {
        const char ch = original.data[end];
        if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r'
                || ch == '\f' || ch == '/' || ch == '>')
            break;
        ++end;
    }
    return QString::fromUtf8(original.data + 1, end - 1).toLower();
}

QString attributeText(const GumboNode *node, const char *name)
{
    if (!node || node->type != GUMBO_NODE_ELEMENT)
        return QString();
    const GumboAttribute *attribute =
            gumbo_get_attribute(&node->v.element.attributes, name);
    if (!attribute)
        return QString();
    return decodeHtmlText(attribute->value);
}

bool isSkippedTag(const QString &tag)
{
    return tag == QLatin1String("script")
            || tag == QLatin1String("style")
            || tag == QLatin1String("wiz_tmp_tag")
            || tag == QLatin1String("head")
            || tag == QLatin1String("title")
            || tag == QLatin1String("meta")
            || tag == QLatin1String("link")
            || tag == QLatin1String("noscript")
            || tag == QLatin1String("template");
}

bool isBlockTag(const QString &tag)
{
    return tag == QLatin1String("html")
            || tag == QLatin1String("body")
            || tag == QLatin1String("address")
            || tag == QLatin1String("article")
            || tag == QLatin1String("aside")
            || tag == QLatin1String("blockquote")
            || tag == QLatin1String("center")
            || tag == QLatin1String("dd")
            || tag == QLatin1String("div")
            || tag == QLatin1String("dl")
            || tag == QLatin1String("dt")
            || tag == QLatin1String("fieldset")
            || tag == QLatin1String("figcaption")
            || tag == QLatin1String("figure")
            || tag == QLatin1String("footer")
            || tag == QLatin1String("form")
            || tag == QLatin1String("h1")
            || tag == QLatin1String("h2")
            || tag == QLatin1String("h3")
            || tag == QLatin1String("h4")
            || tag == QLatin1String("h5")
            || tag == QLatin1String("h6")
            || tag == QLatin1String("header")
            || tag == QLatin1String("li")
            || tag == QLatin1String("main")
            || tag == QLatin1String("nav")
            || tag == QLatin1String("ol")
            || tag == QLatin1String("p")
            || tag == QLatin1String("section")
            || tag == QLatin1String("ul");
}

QString languageFromClass(const QString &classAttribute)
{
    const QStringList tokens = classAttribute.simplified().split(QLatin1Char(' '));
    foreach (const QString &token, tokens) {
        if (token.startsWith(QLatin1String("language-")))
            return token.mid(9);
        if (token.startsWith(QLatin1String("lang-")))
            return token.mid(5);
    }
    return QString();
}

QString codeLanguage(const GumboNode *node)
{
    QString language = languageFromClass(attributeText(node, "class"));
    if (language.isEmpty())
        language = attributeText(node, "data-language");
    if (!language.isEmpty())
        return language;

    const GumboVector *children = nodeChildren(node);
    if (!children)
        return QString();
    for (unsigned int i = 0; i < children->length; ++i) {
        const GumboNode *child = static_cast<const GumboNode *>(children->data[i]);
        if (!child || child->type != GUMBO_NODE_ELEMENT)
            continue;
        if (elementTagName(child) != QLatin1String("code"))
            continue;
        language = languageFromClass(attributeText(child, "class"));
        if (language.isEmpty())
            language = attributeText(child, "data-language");
        if (!language.isEmpty())
            return language;
    }
    return QString();
}

QString inlineCodeSpan(QString text)
{
    text.replace(QChar(0x00A0), QLatin1Char(' '));
    text.replace(QLatin1Char('\n'), QLatin1Char(' '));
    text.replace(QLatin1Char('\r'), QLatin1Char(' '));
    QString ticks = QStringLiteral("`");
    while (text.contains(ticks))
        ticks += QLatin1Char('`');
    if (text.startsWith(QLatin1Char('`')) || text.endsWith(QLatin1Char('`'))
            || text.startsWith(QLatin1Char(' ')) || text.endsWith(QLatin1Char(' ')))
        return ticks + QLatin1Char(' ') + text + QLatin1Char(' ') + ticks;
    return ticks + text + ticks;
}

QString escapeLinkLabelText(const QString &text)
{
    QString escaped;
    escaped.reserve(text.size() + 4);
    for (int i = 0; i < text.size(); ++i) {
        const QChar ch = text.at(i);
        if (ch == QLatin1Char('\\') || ch == QLatin1Char('[') || ch == QLatin1Char(']'))
            escaped += QLatin1Char('\\');
        escaped += ch;
    }
    return escaped;
}

bool isDangerousUrl(const QString &url)
{
    // Browsers ignore ASCII control characters and whitespace inside a scheme.
    QString normalized;
    normalized.reserve(url.size());
    for (int i = 0; i < url.size(); ++i) {
        const QChar ch = url.at(i);
        const ushort code = ch.unicode();
        if (code <= 0x20 || code == 0x7F || ch.isSpace())
            continue;
        normalized += ch;
    }

    const int colon = normalized.indexOf(QLatin1Char(':'));
    if (colon <= 0)
        return false;

    const QString scheme = normalized.left(colon).toLower();
    const ushort first = scheme.at(0).unicode();
    if (!((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z')))
        return false;
    for (int i = 1; i < scheme.size(); ++i) {
        const ushort code = scheme.at(i).unicode();
        const bool valid = (code >= 'a' && code <= 'z')
                || (code >= '0' && code <= '9')
                || code == '+' || code == '-' || code == '.';
        if (!valid)
            return false;
    }

    return scheme == QLatin1String("javascript")
            || scheme == QLatin1String("vbscript")
            || scheme == QLatin1String("livescript")
            || scheme == QLatin1String("mocha")
            || scheme == QLatin1String("data");
}

bool looksLikeHtmlEntity(const QString &text, int ampIndex)
{
    int i = ampIndex + 1;
    if (i >= text.size())
        return false;
    if (text.at(i) == QLatin1Char('#')) {
        ++i;
        bool hex = false;
        if (i < text.size()
                && (text.at(i) == QLatin1Char('x') || text.at(i) == QLatin1Char('X'))) {
            hex = true;
            ++i;
        }
        int digits = 0;
        while (i < text.size()) {
            const QChar ch = text.at(i);
            const ushort code = ch.unicode();
            const bool isDigit = code >= '0' && code <= '9';
            const bool isHex = (code >= 'a' && code <= 'f') || (code >= 'A' && code <= 'F');
            if (!isDigit && !(hex && isHex))
                break;
            ++digits;
            ++i;
        }
        return digits > 0 && i < text.size() && text.at(i) == QLatin1Char(';');
    }
    int chars = 0;
    while (i < text.size() && text.at(i).isLetterOrNumber()) {
        ++chars;
        ++i;
    }
    return chars >= 2 && i < text.size() && text.at(i) == QLatin1Char(';');
}

QString markdownDestination(const QString &url)
{
    const QString trimmed = url.trimmed();
    if (trimmed.isEmpty() || isDangerousUrl(trimmed))
        return QString();

    QString escaped;
    escaped.reserve(trimmed.size() + 8);
    for (int i = 0; i < trimmed.size(); ++i) {
        const QChar ch = trimmed.at(i);
        if (ch == QLatin1Char('&') && looksLikeHtmlEntity(trimmed, i)) {
            // A raw entity-like fragment such as "&copy;" in a link
            // destination is decoded by CommonMark parsers. A backslash
            // escape keeps the URL's literal ampersand intact.
            escaped += QLatin1String("\\&");
            continue;
        }
        const ushort code = ch.unicode();
        const bool encode = code <= 0x20 || code == 0x7F || ch.isSpace()
                || ch == QLatin1Char('(') || ch == QLatin1Char(')')
                || ch == QLatin1Char('<') || ch == QLatin1Char('>')
                || ch == QLatin1Char('\\');
        if (!encode) {
            escaped += ch;
            continue;
        }
        if (code < 0x80) {
            QString hex = QString::number(static_cast<int>(code), 16).toUpper();
            if (hex.size() < 2)
                hex.prepend(QLatin1Char('0'));
            escaped += QLatin1Char('%') + hex;
        } else {
            const QByteArray bytes = QString(ch).toUtf8();
            for (int j = 0; j < bytes.size(); ++j) {
                QString hex = QString::number(
                        static_cast<int>(static_cast<unsigned char>(bytes.at(j))), 16).toUpper();
                if (hex.size() < 2)
                    hex.prepend(QLatin1Char('0'));
                escaped += QLatin1Char('%') + hex;
            }
        }
    }
    return escaped;
}

void collectRawText(GumboNode *node, QString &out)
{
    const GumboVector *children = nodeChildren(node);
    if (!children)
        return;
    for (unsigned int i = 0; i < children->length; ++i) {
        GumboNode *child = static_cast<GumboNode *>(children->data[i]);
        if (!child)
            continue;
        switch (child->type) {
        case GUMBO_NODE_DOCUMENT:
            collectRawText(child, out);
            break;
        case GUMBO_NODE_TEXT:
        case GUMBO_NODE_CDATA:
        case GUMBO_NODE_WHITESPACE:
            out += decodeHtmlText(child->v.text.text);
            break;
        case GUMBO_NODE_ELEMENT: {
            const QString tag = elementTagName(child);
            if (isSkippedTag(tag))
                break;
            if (tag == QLatin1String("br"))
                out += QLatin1Char('\n');
            else
                collectRawText(child, out);
            break;
        }
        default:
            break;
        }
    }
}

QString rawText(GumboNode *node)
{
    QString text;
    collectRawText(node, text);
    return text;
}

class HtmlToMarkdownConverter
{
public:
    QString convert(const QString &html)
    {
        m_out.clear();
        const QByteArray utf8 = html.toUtf8();
        GumboOutput *output = gumbo_parse_with_options(&kGumboDefaultOptions,
                                                       utf8.constData(),
                                                       static_cast<size_t>(utf8.size()));
        if (!output)
            return QString();
        if (output->root)
            walk(output->root);
        gumbo_destroy_output(&kGumboDefaultOptions, output);

        // Every block ends with a newline; the file itself does not need a
        // trailing one after the last line.
        if (m_out.endsWith(QLatin1Char('\n')))
            m_out.chop(1);
        return m_out;
    }

private:
    QString m_out;
    bool m_pendingSpace = false;

    void flushPendingSpace()
    {
        if (!m_pendingSpace)
            return;
        m_pendingSpace = false;
        if (!m_out.isEmpty() && !endsWithNewline(m_out)
                && !m_out.endsWith(QLatin1Char(' ')))
            m_out += QLatin1Char(' ');
    }

    void startBlock()
    {
        m_pendingSpace = false;
        if (!m_out.isEmpty() && !endsWithNewline(m_out))
            m_out += QLatin1Char('\n');
    }

    void endBlock()
    {
        m_pendingSpace = false;
        if (!m_out.isEmpty() && !endsWithNewline(m_out))
            m_out += QLatin1Char('\n');
    }

    void appendTextPiece(const QString &rawPiece)
    {
        if (rawPiece.isEmpty())
            return;
        flushPendingSpace();
        QString piece = rawPiece;
        piece.replace(QChar(0x00A0), QLatin1Char(' '));
        m_out += piece;
    }

    void appendWalkText(const QString &raw)
    {
        if (raw.isEmpty())
            return;
        const bool hasFormattingWhitespace = raw.contains(QLatin1Char('\n'))
                || raw.contains(QLatin1Char('\r'))
                || raw.contains(QLatin1Char('\t'))
                || raw.contains(QLatin1Char('\f'));
        if (!hasFormattingWhitespace) {
            appendTextPiece(raw);
            return;
        }

        int i = 0;
        while (i < raw.size()) {
            if (isAsciiHtmlWhitespace(raw.at(i))) {
                int end = i;
                bool formatting = false;
                while (end < raw.size() && isAsciiHtmlWhitespace(raw.at(end))) {
                    const ushort code = raw.at(end).unicode();
                    if (code == '\n' || code == '\r' || code == '\t' || code == '\f')
                        formatting = true;
                    ++end;
                }
                if (formatting) {
                    // Pretty-printed whitespace collapses to one space between
                    // inline content and is dropped at block edges.
                    if (!m_out.isEmpty() && !endsWithNewline(m_out))
                        m_pendingSpace = true;
                } else {
                    // Ordinary no-newline spaces are kept verbatim for
                    // Markdown-source roundtripping (including &nbsp;).
                    appendTextPiece(raw.mid(i, end - i));
                }
                i = end;
            } else {
                int end = i;
                while (end < raw.size() && !isAsciiHtmlWhitespace(raw.at(end)))
                    ++end;
                appendTextPiece(raw.mid(i, end - i));
                i = end;
            }
        }
    }

    void walk(GumboNode *node)
    {
        if (!node)
            return;
        switch (node->type) {
        case GUMBO_NODE_DOCUMENT:
            walkChildren(node);
            return;
        case GUMBO_NODE_TEXT:
        case GUMBO_NODE_CDATA:
            appendWalkText(decodeHtmlTextRaw(node->v.text.text));
            return;
        case GUMBO_NODE_WHITESPACE: {
            const QString text = decodeHtmlTextRaw(node->v.text.text);
            if (text.isEmpty())
                return;
            if (text.contains(QLatin1Char('\n'))
                    || text.contains(QLatin1Char('\r'))
                    || text.contains(QLatin1Char('\t'))) {
                // Pretty-printed whitespace between inline elements collapses
                // to a single space. Keep it pending until the next inline
                // content so block boundaries never gain leading/trailing spaces.
                if (!m_out.isEmpty() && !endsWithNewline(m_out))
                    m_pendingSpace = true;
                return;
            }
            // Preserve ordinary single/multiple spaces between inline content
            // (Markdown-source lines rely on this, including decoded &nbsp;).
            if (!m_out.isEmpty() && !endsWithNewline(m_out)) {
                flushPendingSpace();
                m_out += text;
            }
            return;
        }
        case GUMBO_NODE_COMMENT:
        case GUMBO_NODE_TEMPLATE:
            return;
        case GUMBO_NODE_ELEMENT:
            break;
        default:
            return;
        }

        const QString tag = elementTagName(node);
        if (isSkippedTag(tag))
            return;

        if (tag == QLatin1String("img")) {
            flushPendingSpace();
            appendImage(node, m_out);
            return;
        }
        if (tag == QLatin1String("br")) {
            m_pendingSpace = false;
            m_out += QLatin1Char('\n');
            return;
        }
        if (tag == QLatin1String("a")) {
            flushPendingSpace();
            appendAnchor(node, m_out, false);
            return;
        }
        if (tag == QLatin1String("table")) {
            appendTable(node);
            return;
        }
        if (tag == QLatin1String("pre")) {
            m_pendingSpace = false;
            appendFencedCode(m_out, rawText(node), codeLanguage(node));
            return;
        }
        if (tag == QLatin1String("code")) {
            const QString text = rawText(node);
            const QString language = codeLanguage(node);
            if (text.contains(QLatin1Char('\n')) || !language.isEmpty()) {
                m_pendingSpace = false;
                appendFencedCode(m_out, text, language);
            } else {
                flushPendingSpace();
                m_out += inlineCodeSpan(text);
            }
            return;
        }
        if (tag == QLatin1String("hr")) {
            startBlock();
            m_out += QLatin1String("---");
            m_out += QLatin1Char('\n');
            return;
        }

        if (isBlockTag(tag)) {
            startBlock();
            walkChildren(node);
            endBlock();
            return;
        }
        walkChildren(node);
    }

    void walkChildren(GumboNode *node)
    {
        const GumboVector *children = nodeChildren(node);
        if (!children)
            return;
        for (unsigned int i = 0; i < children->length; ++i)
            walk(static_cast<GumboNode *>(children->data[i]));
    }

    static void appendImage(GumboNode *node, QString &out)
    {
        const QString src = markdownDestination(attributeText(node, "src"));
        if (src.isEmpty())
            return;
        QString alt = attributeText(node, "alt");
        alt.replace(QLatin1Char('\n'), QLatin1Char(' '));
        alt.replace(QLatin1Char('\r'), QLatin1Char(' '));
        alt = escapeLinkLabelText(alt);
        out += QLatin1String("![") + alt + QLatin1String("](") + src + QLatin1Char(')');
    }

    static void appendAnchor(GumboNode *node, QString &out, bool inTableCell)
    {
        QString inner;
        renderInlineChildren(node, inner, inTableCell, true);
        inner = inner.trimmed();
        inner.replace(QLatin1Char('\n'), QLatin1Char(' '));
        inner.replace(QLatin1Char('\r'), QLatin1Char(' '));
        if (inner.isEmpty())
            return;
        const QString rawHref = attributeText(node, "href").trimmed();
        const QString href = markdownDestination(rawHref);
        if (href.isEmpty() || inner == rawHref) {
            out += inner;
            return;
        }
        out += QLatin1Char('[') + inner + QLatin1String("](") + href + QLatin1Char(')');
    }

    static void appendFencedCode(QString &out, QString text, const QString &language)
    {
        if (text.endsWith(QLatin1Char('\n')))
            text.chop(1);
        QString fence = QStringLiteral("```");
        while (text.contains(fence))
            fence += QLatin1Char('`');
        if (!out.isEmpty() && !endsWithNewline(out))
            out += QLatin1Char('\n');
        out += fence + language + QLatin1Char('\n') + text + QLatin1Char('\n') + fence
                + QLatin1Char('\n');
    }

    void appendTable(GumboNode *table)
    {
        const QString markdown = renderTable(table);
        if (markdown.isEmpty())
            return;
        startBlock();
        m_out += markdown;
        if (!endsWithNewline(m_out))
            m_out += QLatin1Char('\n');
    }

    static void collectTableRows(GumboNode *node, QVector<QVector<QString>> &rows)
    {
        const GumboVector *children = nodeChildren(node);
        if (!children)
            return;
        for (unsigned int i = 0; i < children->length; ++i) {
            GumboNode *child = static_cast<GumboNode *>(children->data[i]);
            if (!child || child->type != GUMBO_NODE_ELEMENT)
                continue;
            const QString tag = elementTagName(child);
            if (tag == QLatin1String("tr")) {
                rows.append(renderTableRow(child));
            } else if (tag == QLatin1String("thead")
                       || tag == QLatin1String("tbody")
                       || tag == QLatin1String("tfoot")) {
                collectTableRows(child, rows);
            }
        }
    }

    static QVector<QString> renderTableRow(GumboNode *row)
    {
        const int kMaxColspan = 100;
        QVector<QString> cells;
        const GumboVector *children = nodeChildren(row);
        if (!children)
            return cells;
        for (unsigned int i = 0; i < children->length; ++i) {
            GumboNode *cell = static_cast<GumboNode *>(children->data[i]);
            if (!cell || cell->type != GUMBO_NODE_ELEMENT)
                continue;
            const QString tag = elementTagName(cell);
            if (tag != QLatin1String("td") && tag != QLatin1String("th"))
                continue;
            cells.append(renderTableCell(cell));
            int colspan = 1;
            bool ok = false;
            const int parsedColspan = attributeText(cell, "colspan").trimmed().toInt(&ok);
            if (ok && parsedColspan > 1)
                colspan = qMin(parsedColspan, kMaxColspan);
            if (colspan > 1) {
                for (int span = 1; span < colspan; ++span)
                    cells.append(QString());
            }
        }
        return cells;
    }

    static QString renderTableCell(GumboNode *cell)
    {
        QString text;
        renderInlineChildren(cell, text, true);
        text.replace(QLatin1String("\r\n"), QLatin1String("\n"));
        text.replace(QLatin1Char('\r'), QLatin1Char('\n'));

        const QStringList sourceLines = text.split(QLatin1Char('\n'));
        QStringList lines;
        foreach (const QString &line, sourceLines) {
            const QString trimmed = line.trimmed();
            if (!trimmed.isEmpty())
                lines.append(trimmed);
        }
        QString result = lines.join(QStringLiteral("<br>"));
        result.replace(QLatin1Char('|'), QLatin1String("\\|"));
        return result;
    }

    static QString renderTable(GumboNode *table)
    {
        QVector<QVector<QString>> rows;
        collectTableRows(table, rows);
        if (rows.isEmpty())
            return QString();

        int columns = 0;
        for (int r = 0; r < rows.size(); ++r)
            columns = qMax(columns, rows.at(r).size());
        if (columns == 0)
            return QString();

        QStringList lines;
        for (int r = 0; r < rows.size(); ++r) {
            const QVector<QString> &row = rows.at(r);
            QString line = QStringLiteral("|");
            for (int c = 0; c < columns; ++c) {
                const QString cell = c < row.size() ? row.at(c) : QString();
                line += QLatin1Char(' ') + cell + QLatin1String(" |");
            }
            lines.append(line);
            if (r == 0) {
                QString separator = QStringLiteral("|");
                for (int c = 0; c < columns; ++c)
                    separator += QLatin1String(" --- |");
                lines.append(separator);
            }
        }
        return lines.join(QLatin1Char('\n'));
    }

    static void renderInlineChildren(GumboNode *node, QString &out, bool inTableCell,
                                     bool escapeLinkLabel = false)
    {
        const GumboVector *children = nodeChildren(node);
        if (!children)
            return;
        for (unsigned int i = 0; i < children->length; ++i)
            renderInlineNode(static_cast<GumboNode *>(children->data[i]), out, inTableCell,
                             escapeLinkLabel);
    }

    static void renderInlineNode(GumboNode *node, QString &out, bool inTableCell,
                                 bool escapeLinkLabel = false)
    {
        if (!node)
            return;
        switch (node->type) {
        case GUMBO_NODE_DOCUMENT:
            renderInlineChildren(node, out, inTableCell, escapeLinkLabel);
            return;
        case GUMBO_NODE_TEXT:
        case GUMBO_NODE_CDATA: {
            const QString text = decodeHtmlText(node->v.text.text);
            out += escapeLinkLabel ? escapeLinkLabelText(text) : text;
            return;
        }
        case GUMBO_NODE_WHITESPACE: {
            const QString text = decodeHtmlText(node->v.text.text);
            if (!text.isEmpty())
                out += QLatin1Char(' ');
            return;
        }
        case GUMBO_NODE_COMMENT:
        case GUMBO_NODE_TEMPLATE:
            return;
        case GUMBO_NODE_ELEMENT:
            break;
        default:
            return;
        }

        const QString tag = elementTagName(node);
        if (isSkippedTag(tag))
            return;

        if (tag == QLatin1String("img")) {
            appendImage(node, out);
            return;
        }
        if (tag == QLatin1String("br")) {
            out += inTableCell ? QLatin1String("<br>") : QLatin1String("\n");
            return;
        }
        if (tag == QLatin1String("a")) {
            if (escapeLinkLabel)
                renderInlineChildren(node, out, inTableCell, true);
            else
                appendAnchor(node, out, inTableCell);
            return;
        }
        if (tag == QLatin1String("table")) {
            const QString table = renderTable(node);
            if (table.isEmpty())
                return;
            if (!out.isEmpty() && !endsWithNewline(out))
                out += QLatin1Char('\n');
            out += table;
            if (!endsWithNewline(out))
                out += QLatin1Char('\n');
            return;
        }
        if (tag == QLatin1String("pre") || tag == QLatin1String("code")) {
            QString text = rawText(node);
            if (inTableCell)
                text.replace(QLatin1Char('\n'), QLatin1String("<br>"));
            if (!inTableCell && tag == QLatin1String("pre")) {
                appendFencedCode(out, text, codeLanguage(node));
            } else if (!inTableCell && text.contains(QLatin1Char('\n'))) {
                appendFencedCode(out, text, codeLanguage(node));
            } else {
                out += inlineCodeSpan(text);
            }
            return;
        }
        if (isBlockTag(tag)) {
            if (!out.isEmpty() && !endsWithNewline(out))
                out += QLatin1Char('\n');
            renderInlineChildren(node, out, inTableCell, escapeLinkLabel);
            if (!out.isEmpty() && !endsWithNewline(out))
                out += QLatin1Char('\n');
            return;
        }
        renderInlineChildren(node, out, inTableCell, escapeLinkLabel);
    }
};

} // namespace

QString WizFileExporter::htmlToMarkdown(const QString &html)
{
    if (html.isEmpty())
        return QString();
    HtmlToMarkdownConverter converter;
    return converter.convert(html);
}

WizFileExporter::WizFileExporter(WizDatabaseManager& dbMgr, QObject *parent)
    : QObject(parent)
    , m_dbMgr(dbMgr)
{

}

bool WizFileExporter::exportNote(
    const WIZDOCUMENTDATA &doc,
    const QString &destFolder,
    const ExportFormat format,
    bool compress /*= false*/,
    bool exportMetaInfo /*= true*/,
    bool noTitleFolderIfPossible /*= false*/,
    QString *errorMsg /*= nullptr*/)
{
    WizDatabase& db = m_dbMgr.db(doc.strKbGUID);
    if (!WizMakeSureDocumentExistAndBlockWidthEventloop(db, doc)) {
        if (errorMsg)
            *errorMsg = "Can't download document: " + doc.strTitle;
        return false;
    }

    CString folder = doc.strTitle;
    WizMakeValidFileNameNoPath(folder);

    QDir docFolder(destFolder);
    if (!docFolder.mkpath(folder)) {
        if (errorMsg)
            *errorMsg = "Can't make directory: " +
                docFolder.filePath(folder);
        return false;
    }
    docFolder.cd(folder);

    // Write meta info
    if (exportMetaInfo) {
        if (!writeDocumentInfoToJsonFile(doc, docFolder.filePath("metainfo.json"))) {
            if (errorMsg)
                *errorMsg =  "Can't save meta info to json file: " +
                    docFolder.filePath("metainfo.json");
            return false;
        }
    }

    // Export attachments, download if neccessary
    CWizDocumentAttachmentDataArray arrayAttachment;
    db.getDocumentAttachments(doc.strGUID, arrayAttachment);
    if (!arrayAttachment.empty())
        docFolder.mkpath("attachments");
    for (auto &att : arrayAttachment) {
        if (!exportAttachment(att, docFolder.filePath("attachments"))) {
            if (errorMsg)
                *errorMsg = "Can't export attachment: " +
                    att.strName.remove(0, GUIDLEN);
            return false;
        }
    }

    // Unzip index.html and index_files/
    QString strHtmlFile = docFolder.filePath("index.html");
    if (db.documentToHtmlFile(doc, docFolder.absolutePath() + "/")) {
        QString strHtml;
        if (!WizLoadUnicodeTextFromFile(strHtmlFile, strHtml)) {
            if (errorMsg)
                *errorMsg = "Can't load html file: " + strHtmlFile;
            return false;
        }

        switch (format) {
        case Markdown:
        {
            QString outputFilePath = docFolder.filePath("index.md");
            if (!extractMarkdownToFile(strHtml, outputFilePath))
                return false;
            docFolder.remove("index.html");
            break;
        }
        case HTML:
        default:
            break;
        }

    } else {
        if (errorMsg)
            *errorMsg = "Can't unzip document to " +
                docFolder.absolutePath();
        return false;
    }

    if (compress) {
        if (!compressDocumentFolder(docFolder.absolutePath())) {
            if (errorMsg) *errorMsg = "Can't remove folder after compress";
        }
    }

    if (!compress && noTitleFolderIfPossible) {
        QFileInfoList entries = docFolder.entryInfoList(QDir::AllEntries | QDir::NoDotAndDotDot);
        if (entries.length() != 1)
            return true;

        QDir dest = docFolder;
        dest.cdUp();

        QFileInfo &indexFile = entries.first();
        QString suffix = indexFile.suffix();
        QString destFileName = folder.endsWith("." + suffix, Qt::CaseInsensitive)
                ? folder : folder + "." + suffix;

        if (errorMsg) *errorMsg = "Error for noTitleFolderIfPossible";
        if (!QFile::rename(indexFile.absoluteFilePath(),
                           dest.absoluteFilePath(indexFile.fileName())))
            return false;
        if (!docFolder.removeRecursively())
            return false;
        if (!dest.rename(indexFile.fileName(), destFileName))
            return false;
        if (errorMsg) errorMsg->clear();
    }

    return true;
}

bool WizFileExporter::exportAttachment(
        const WIZDOCUMENTATTACHMENTDATAEX &att,
        const QString &destFolder)
{
    WizDatabase& db = m_dbMgr.db(att.strKbGUID);
    bool bIsLocal = db.isObjectDataDownloaded(att.strGUID, "attachment");
    QString strFileName = db.getAttachmentFileName(att.strGUID);
    bool bExists = WizPathFileExists(strFileName);
    if (!bIsLocal || !bExists) {
        bool ok = WizMakeSureAttachmentExistAndBlockWidthEventloop(db, att);
        if (!ok) return false;
    }

    QFileInfo attfile(strFileName);
    QString newFilename = destFolder + "/" + attfile.fileName().remove(0, GUIDLEN);

    if (QFile::exists(newFilename))
        QFile::remove(newFilename);

    return QFile::copy(attfile.absoluteFilePath(), newFilename);
}

bool WizFileExporter::extractMarkdownToFile(const QString &htmlContent, const QString &outputFile) {
    QString strText = htmlToMarkdown(htmlContent);

    // write text to file
    if (!WizSaveUnicodeTextToUtf8File(outputFile, strText)) {
        return false;
    }

    return true;
}

bool WizFileExporter::writeDocumentInfoToJsonFile(const WIZDOCUMENTDATA &doc, const QString &outputFIle)
{
    Json::Value metainfo;
    WIZDOCUMENTDATAEX data(doc);
    if (!data.toJson(metainfo)) {
        return false;
    }

    // Convert tagGUID to tag text
    WizDatabase& db = m_dbMgr.db(doc.strKbGUID);
    metainfo["tags"] = db.getDocumentTagDisplayNameText(doc.strGUID).toStdString();

    Json::StreamWriterBuilder wbuilder;
    wbuilder["indentation"] = "\t";
    QString metainfoDocument = QString::fromStdString(Json::writeString(wbuilder, metainfo));
    if (!WizSaveUnicodeTextToUtf8File(outputFIle, metainfoDocument)) {
        return false;
    }

    return true;
}

bool WizFileExporter::compressDocumentFolder(const QString &folder, bool removeSource) {
    if (!JlCompress::compressDir(folder + ".zip", folder, true))
        return false;

    if (removeSource && !QDir(folder).removeRecursively())
        return false;

    return true;
}
