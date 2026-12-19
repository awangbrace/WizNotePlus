#include "WizFileImporter.h"
#include <QFile>
#include <QFileInfo>
#include <QDir>
#include <QTextStream>
#include <QDebug>
#include <QRegularExpression>
#include <QUrl>
#include <QMap>
#include <QSet>
#include <QVector>

#include "utils/WizPathResolve.h"
#include "utils/WizMisc.h"
#include "html/WizHtmlCollector.h"
#include "share/WizMisc.h"
#include "share/WizRtfReader.h"
#include "database/WizDatabase.h"
#include "core/WizNoteManager.h"
#include "mac/WizMacHelper.h"

WizFileImporter::WizFileImporter(WizDatabaseManager& dbMgr, QObject *parent)
    : QObject(parent)
    , m_dbMgr(dbMgr)
{
}

void WizFileImporter::importFiles(const QStringList& strFiles, const QString& strTargetFolderLocation)
{
    WIZTAGDATA tag;
    importFiles(strFiles, "", strTargetFolderLocation, tag);
}

void WizFileImporter::importFiles(const QStringList& strFiles, const QString& strKbGUID, const WIZTAGDATA& tag)
{
    QString location = m_dbMgr.db(strKbGUID).getDefaultNoteLocation();
    importFiles(strFiles, strKbGUID, location, tag);
}

/**
 * @brief Import files in bulk
 * @param strFiles List of file paths to import
 * @param strKbGUID
 * @param strTargetFolderLocation Path of target category
 * @param tag Tag for document
 */
void WizFileImporter::importFiles(const QStringList& strFiles, const QString& strKbGUID,
                                   const QString& strTargetFolderLocation, const WIZTAGDATA& tag)
{
    int nTotal = strFiles.count();
    int nFailed = 0;
    QString text(tr("%1 file(s) import failed:"));
    text += "\n";
    for (int i = 0; i < nTotal; ++i)
    {
        QString strFile = strFiles.at(i);
        if (!importFile(strFile, strKbGUID, strTargetFolderLocation, tag))
        {
            ++nFailed;
            text.append(strFile).append("\n");
        }

        emit importProgress(nTotal, i + 1);
    }
    text = text.arg(nFailed);
    emit importFinished(nFailed == 0, text, m_strKbGuid);
}

/**
 * @brief Load pure html file with local text encodings
 * 
 * @param strFileName 
 * @return QString 
 */
QString WizFileImporter::loadHtmlFileToHtml(const QString& strFileName)
{
    QFile file(strFileName);
    if(!file.open(QIODevice::ReadOnly|QIODevice::Text))
        return "";
    QTextStream in(&file);
    QString ret = in.readAll();
    file.close();

    return ret;
}

/**
 * @brief Load UTF-8 encoded html file.
 * 
 * @param strFileName 
 * @param isUTF8 
 * @return QString 
 */
QString WizFileImporter::loadHtmlFileToHtml(const QString& strFileName, const char *encoding)
{
    QFile file(strFileName);
    if(!file.open(QIODevice::ReadOnly|QIODevice::Text))
        return "";
    QTextStream in(&file);
    in.setCodec(encoding);
    QString ret = in.readAll();
    file.close();

    return ret;
}

/**
 * @brief 将纯文本导入成HTML
 * @param strFileName 文件地址
 * @return
 */
QString WizFileImporter::loadTextFileToHtml(const QString& strFileName)
{
    QFile file(strFileName);
    if(!file.open(QIODevice::ReadOnly|QIODevice::Text))
        return "";
    QTextStream in(&file);
    QString ret = in.readAll();
    file.close();
    ret = ret.toHtmlEscaped();
    ret.replace("\n","<br>");
    ret.replace(" ","&nbsp;");

    return ret;
}

QString WizFileImporter::loadTextFileToHtml(const QString& strFileName, const char *encoding)
{
    QFile file(strFileName);
    if(!file.open(QIODevice::ReadOnly|QIODevice::Text))
        return "";
    QTextStream in(&file);
    in.setCodec(encoding);
    QString ret = in.readAll();
    file.close();
    ret = ret.toHtmlEscaped();
    ret.replace("\n","<br>");
    ret.replace(" ","&nbsp;");

    return ret;
}

namespace
{
QString markdownLineToHtml(const QString& line)
{
    QString text = line;
    // Keep the same space encoding as the desktop editor's space2HTML so that
    // leading indentation, consecutive spaces and tabs survive the round trip
    // back to Markdown source (the reader converts NBSP back to plain spaces).
    text.replace('\t', "    ");
    text = text.toHtmlEscaped();
    text.replace("  ", "&nbsp; ");
    text.replace("  ", "&nbsp; ");
    if (text.startsWith(' '))
        text.replace(0, 1, "&nbsp;");
    return text;
}

QString uniqueResourceName(const QString& fileName, const QSet<QString>& usedNames)
{
    if (!usedNames.contains(fileName))
        return fileName;

    QFileInfo info(fileName);
    const QString base = info.completeBaseName();
    const QString suffix = info.suffix();
    for (int i = 1; ; ++i)
    {
        QString name = base + "-" + QString::number(i);
        if (!suffix.isEmpty())
            name += "." + suffix;
        if (!usedNames.contains(name))
            return name;
    }
}

QString sanitizeMarkdownImageFileName(const QString& fileName)
{
    // Markdown link destinations treat spaces, parentheses and angle brackets
    // as syntax, and the note resource collector matches image files by their
    // literal file name in the HTML. Keep copied resource names in the
    // conservative URL-unreserved character set (non-ASCII names stay readable)
    // instead of relying on percent-encoding or angle-bracket destinations.
    QString safe;
    safe.reserve(fileName.size());
    for (const QChar ch : fileName)
    {
        const ushort u = ch.unicode();
        const bool unreserved =
                (u >= 'a' && u <= 'z') || (u >= 'A' && u <= 'Z')
                || (u >= '0' && u <= '9')
                || u == '-' || u == '.' || u == '_' || u == '~';
        if (unreserved || (u >= 0x80 && !ch.isSpace()))
            safe += ch;
        else
            safe += '_';
    }
    return safe.isEmpty() ? QString("image") : safe;
}

bool isGfmTableDelimiterRow(const QString& line)
{
    QString trimmed = line.trimmed();
    if (!trimmed.contains('|'))
        return false;
    if (trimmed.startsWith('|'))
        trimmed.remove(0, 1);
    if (trimmed.endsWith('|'))
        trimmed.chop(1);
    const QStringList cells = trimmed.split('|');
    if (cells.isEmpty())
        return false;
    for (const QString& cell : cells)
    {
        QString c = cell.trimmed();
        if (c.startsWith(':'))
            c.remove(0, 1);
        if (c.endsWith(':'))
            c.chop(1);
        if (c.isEmpty())
            return false;
        for (const QChar ch : c)
        {
            if (ch != '-')
                return false;
        }
    }
    return true;
}

QVector<bool> findGfmTableLines(const QStringList& lines,
                                const QStringList& maskedLines)
{
    QVector<bool> tableLine(lines.size(), false);
    for (int i = 1; i < lines.size(); ++i)
    {
        if (!isGfmTableDelimiterRow(maskedLines.at(i)))
            continue;
        if (lines.at(i - 1).trimmed().isEmpty()
                || !maskedLines.at(i - 1).contains('|'))
            continue;
        tableLine[i - 1] = true;
        int row = i;
        while (row < lines.size())
        {
            if (lines.at(row).trimmed().isEmpty()
                    || !maskedLines.at(row).contains('|'))
                break;
            tableLine[row] = true;
            ++row;
        }
    }
    return tableLine;
}

bool isIndentedCodeLine(const QString& line)
{
    return line.startsWith("    ") || line.startsWith('\t');
}

struct MarkdownCodeAnalysis
{
    QVector<bool> ignored;
    QStringList maskedLines;
};

MarkdownCodeAnalysis analyzeMarkdownCode(const QString& markdown)
{
    const QStringList lines = markdown.split('\n');
    QVector<bool> fencedLines(lines.size(), false);
    QVector<bool> indentedLines(lines.size(), false);

    bool inFence = false;
    QChar fenceChar;
    int fenceLen = 0;
    for (int i = 0; i < lines.size(); ++i)
    {
        const QString& line = lines.at(i);
        int first = 0;
        while (first < line.size()
               && (line.at(first) == ' ' || line.at(first) == '\t'))
            ++first;

        if (inFence)
        {
            fencedLines[i] = true;
            if (first < line.size() && line.at(first) == fenceChar)
            {
                int run = 0;
                while (first + run < line.size()
                       && line.at(first + run) == fenceChar)
                    ++run;
                if (run >= fenceLen
                        && line.mid(first + run).trimmed().isEmpty())
                    inFence = false;
            }
            continue;
        }

        if (first < line.size())
        {
            const QChar ch = line.at(first);
            if (ch == '`' || ch == '~')
            {
                int run = 0;
                while (first + run < line.size()
                       && line.at(first + run) == ch)
                    ++run;
                if (run >= 3)
                {
                    const QString info = line.mid(first + run);
                    if (!(ch == '`' && info.contains('`')))
                    {
                        fencedLines[i] = true;
                        inFence = true;
                        fenceChar = ch;
                        fenceLen = run;
                        continue;
                    }
                }
            }
        }
        if (isIndentedCodeLine(line))
            indentedLines[i] = true;
    }

    MarkdownCodeAnalysis analysis;
    analysis.ignored = QVector<bool>(markdown.size(), false);

    int linePos = 0;
    for (int i = 0; i < lines.size(); ++i)
    {
        if (fencedLines.at(i) || indentedLines.at(i))
        {
            for (int j = 0; j < lines.at(i).size(); ++j)
                analysis.ignored[linePos + j] = true;
        }
        linePos += lines.at(i).size();
        if (i + 1 < lines.size())
            ++linePos;
    }

    // Inline code spans use a backtick run of N characters closed by the next
    // run of exactly N backticks. Fenced/indented code is already masked, so
    // backticks inside those blocks cannot pair with text outside.
    const int n = markdown.size();
    for (int i = 0; i < n;)
    {
        if (analysis.ignored.at(i))
        {
            ++i;
            continue;
        }
        if (markdown.at(i) == '\\')
        {
            i += (i + 1 < n) ? 2 : 1;
            continue;
        }
        if (markdown.at(i) != '`')
        {
            ++i;
            continue;
        }

        const int runStart = i;
        while (i < n && markdown.at(i) == '`' && !analysis.ignored.at(i))
            ++i;
        const int runLen = i - runStart;
        if (runLen == 0)
            continue;

        int j = i;
        int closeEnd = -1;
        while (j < n)
        {
            if (analysis.ignored.at(j))
                break;
            if (markdown.at(j) == '`')
            {
                const int closeStart = j;
                while (j < n && markdown.at(j) == '`'
                       && !analysis.ignored.at(j))
                    ++j;
                if (j - closeStart == runLen)
                {
                    closeEnd = j;
                    break;
                }
            }
            else
            {
                ++j;
            }
        }
        if (closeEnd >= 0)
        {
            for (int k = runStart; k < closeEnd; ++k)
            {
                if (markdown.at(k) != '\n')
                    analysis.ignored[k] = true;
            }
            i = closeEnd;
        }
    }

    QString masked = markdown;
    for (int i = 0; i < masked.size(); ++i)
    {
        if (analysis.ignored.at(i) && masked.at(i) != '\n')
            masked[i] = ' ';
    }
    analysis.maskedLines = masked.split('\n');
    return analysis;
}
}

/**
 * @brief 将 Markdown 源转换为笔记存储用的 HTML，并把相对图片复制到资源目录
 * @param strFileName Markdown 文件路径
 * @param strResourceFolder 目标 index_files 目录（为空时只重写引用不复制文件）
 * @return 存储用 HTML（HTML 文本中保留 Markdown 语法）
 */
QString WizFileImporter::loadMarkdownFileToHtml(const QString& strFileName,
                                                const QString& strResourceFolder,
                                                bool* ok)
{
    if (ok)
        *ok = false;
    const QFileInfo fileInfo(strFileName);
    if (!fileInfo.exists() || !fileInfo.isFile())
        return "";
    QFile file(strFileName);
    if (!file.open(QIODevice::ReadOnly))
        return "";
    QTextStream in(&file);
    in.setCodec("UTF-8");
    QString markdown = in.readAll();
    const bool readOk = in.status() == QTextStream::Ok
            && file.error() == QFileDevice::NoError;
    file.close();
    if (!readOk)
        return "";
    if (ok)
        *ok = true;

    if (markdown.startsWith(QChar(0xFEFF)))
        markdown.remove(0, 1);
    markdown.replace("\r\n", "\n");
    markdown.replace('\r', '\n');

    QString resourceFolder = strResourceFolder;
    if (!resourceFolder.isEmpty())
    {
        if (!resourceFolder.endsWith('/'))
            resourceFolder += '/';
        QDir().mkpath(resourceFolder);
    }

    const QString mdDir = QFileInfo(strFileName).absolutePath();
    QMap<QString, QString> copiedSources;
    QSet<QString> usedNames;
    const MarkdownCodeAnalysis code = analyzeMarkdownCode(markdown);

    // Rewrite ![alt](path) image references before escaping the Markdown source.
    // Destination may use angle brackets (spaces are allowed there) or a
    // balanced pair of parentheses inside the path, e.g. ![x](<a (1).png>).
    QRegularExpression imageRe(
            "!\\[([^\\]]*)\\]\\(((?:[^()\\r\\n]|\\([^()\\r\\n]*\\))+)\\)");
    QRegularExpressionMatchIterator it = imageRe.globalMatch(markdown);
    QString rewritten;
    int lastEnd = 0;
    while (it.hasNext())
    {
        QRegularExpressionMatch match = it.next();
        rewritten += markdown.mid(lastEnd, match.capturedStart() - lastEnd);
        lastEnd = match.capturedEnd();

        const QString alt = match.captured(1);
        const QString inner = match.captured(2).trimmed();
        if (code.ignored.at(match.capturedStart()))
        {
            rewritten += match.captured(0);
            continue;
        }
        QString pathPart;
        QString titlePart;
        if (inner.startsWith('<'))
        {
            int gt = inner.indexOf('>');
            if (gt <= 0)
            {
                rewritten += match.captured(0);
                continue;
            }
            pathPart = inner.mid(1, gt - 1);
            titlePart = inner.mid(gt + 1);
        }
        else
        {
            int ws = -1;
            for (int i = 0; i < inner.size(); ++i)
            {
                if (inner.at(i).isSpace())
                {
                    ws = i;
                    break;
                }
            }
            if (ws >= 0)
            {
                pathPart = inner.left(ws);
                titlePart = inner.mid(ws);
            }
            else
            {
                pathPart = inner;
            }
        }

        QUrl url(pathPart);
        if (pathPart.isEmpty() || pathPart.startsWith("//")
                || !url.scheme().isEmpty())
        {
            rewritten += match.captured(0);
            continue;
        }

        QString relativePath = pathPart;
        relativePath.replace('\\', '/');
        relativePath = QUrl::fromPercentEncoding(relativePath.toUtf8());
        const QString sourcePath = QDir(mdDir).absoluteFilePath(relativePath);
        QFileInfo sourceInfo(sourcePath);
        if (!sourceInfo.exists() || !sourceInfo.isFile())
        {
            rewritten += match.captured(0);
            continue;
        }

        QString destName;
        if (copiedSources.contains(sourcePath))
        {
            destName = copiedSources.value(sourcePath);
        }
        else
        {
            destName = uniqueResourceName(
                        sanitizeMarkdownImageFileName(sourceInfo.fileName()),
                        usedNames);
            if (!resourceFolder.isEmpty())
            {
                const QString destPath = resourceFolder + destName;
                if (QFile::exists(destPath))
                    QFile::remove(destPath);
                if (!QFile::copy(sourcePath, destPath))
                {
                    rewritten += match.captured(0);
                    continue;
                }
            }
            copiedSources.insert(sourcePath, destName);
            usedNames.insert(destName);
        }

        const QString dest = "index_files/" + destName;
        rewritten += "![" + alt + "](" + dest + titlePart + ")";
    }
    rewritten += markdown.mid(lastEnd);

    QString body;
    const QStringList lines = rewritten.split('\n');
    const MarkdownCodeAnalysis finalCode = analyzeMarkdownCode(rewritten);
    const QVector<bool> tableLines = findGfmTableLines(lines, finalCode.maskedLines);
    for (int i = 0; i < lines.size();)
    {
        if (!lines.at(i).isEmpty())
        {
            if (i > 0 && tableLines.at(i - 1) && isIndentedCodeLine(lines.at(i)))
                body += "<br/><br/>";
            body += "<div>" + markdownLineToHtml(lines.at(i)) + "</div>";
            ++i;
            continue;
        }

        // The bundled Markdown reader drops one newline after a GFM table, so a
        // single blank line between a table and an indented code block is not
        // enough for the code block to render. Keep two empty storage lines in
        // that case (the reader converts each <br/> back to a newline).
        const int blankStart = i;
        while (i < lines.size() && lines.at(i).isEmpty())
            ++i;
        int blankCount = i - blankStart;
        const bool afterTable = blankStart > 0 && tableLines.at(blankStart - 1);
        const bool beforeIndentedCode = i < lines.size() && isIndentedCodeLine(lines.at(i));
        if (afterTable && beforeIndentedCode && blankCount < 2)
            blankCount = 2;
        for (int j = 0; j < blankCount; ++j)
        {
            body += "<br/>";
        }
    }

    QString html = "<!DOCTYPE html>\n<html>\n<head>\n"
                   "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=utf-8\">\n"
                   "</head>\n"
                   "<body class=\"wiz-editor-body\" data-wiz-document-type=\"common\">";
    html += body;
    html += "</body>\n</html>";
    return html;
}

QString WizFileImporter::loadMarkdownFileToHtml(const QString& strFileName)
{
    return loadMarkdownFileToHtml(strFileName, QString(), nullptr);
}

QString WizFileImporter::loadImageFileToHtml(const QString& strFileName)
{
    return QString("<img border=\"0\" src=\"%1\" />")
            .arg(QUrl::fromLocalFile(strFileName).toString());
}

/**
 * @brief Import file into WizNote database.
 * @param strFile File path
 * @param strKbGUID
 * @param strLocation
 * @param tag
 * @return
 */
bool WizFileImporter::importFile(const QString& strFile, const QString& strKbGUID,
                                  const QString& strLocation, const WIZTAGDATA& tag)
{
    m_strKbGuid = strKbGUID;
    QFileInfo fi(strFile);
    QString strHtml;
    QStringList textExtList, markdownExtList, imageExtList, rtfExtList, docExtList, htmlExtList;
    textExtList << "txt" << "mht" << "cpp" << "h";
    markdownExtList << "md" << "markdown";
    imageExtList << "jpg" << "png" << "gif" << "tiff" << "jpeg" << "bmp" << "svg";
    rtfExtList << "rtf";
    docExtList << "doc" << "docx" << "pages";
    htmlExtList << "html" << "htm";

#ifdef Q_OS_MAC
    QStringList webExtList;
    webExtList << "webarchive";
#endif
    bool addAttach = false;
    bool containsImage = false;
    bool isMarkdown = false;
    QString strTempFolder;
    QString strNoteHtmlFile;
    QString docType = fi.suffix();
    //
    qDebug() << "import file type: " << docType;
    //
    if (markdownExtList.contains(docType, Qt::CaseInsensitive))
    {
        isMarkdown = true;
        strTempFolder = Utils::WizPathResolve::tempPath()
                        + "markdown-import-" + WizGenGUIDLowerCaseLetterOnly() + "/";
        QDir().mkpath(strTempFolder + "index_files");
        bool markdownLoaded = false;
        strHtml = loadMarkdownFileToHtml(strFile, strTempFolder + "index_files/",
                                        &markdownLoaded);
        if (!markdownLoaded)
        {
            QDir(strTempFolder).removeRecursively();
            return false;
        }
        strNoteHtmlFile = strTempFolder + "index.html";
        QFile htmlFile(strNoteHtmlFile);
        if (!htmlFile.open(QIODevice::WriteOnly | QIODevice::Truncate))
        {
            QDir(strTempFolder).removeRecursively();
            return false;
        }
        htmlFile.write(strHtml.toUtf8());
        htmlFile.close();
        addAttach = true;
    }
    else if (textExtList.contains(docType,Qt::CaseInsensitive))
    {
        strHtml = loadTextFileToHtml(strFile, "UTF-8");
        addAttach = true;
    }
    else if (imageExtList.contains(docType,Qt::CaseInsensitive))
    {
        strHtml = loadImageFileToHtml(strFile);
        containsImage = true;
    }
    else if (htmlExtList.contains(docType, Qt::CaseInsensitive))
    {
        strHtml = loadHtmlFileToHtml(strFile, "UTF-8");
        containsImage = true;
        addAttach = true;
    }
#ifdef Q_OS_MAC
    else if (rtfExtList.contains(docType, Qt::CaseInsensitive))
    {
        if (!wizDocumentToHtml(strFile, RTFTextDocumentType, strHtml))
            return false;
        WizGetBodyContentFromHtml(strHtml, true);
        addAttach = true;
    }
    else if (docExtList.contains(docType))
    {
        if (!wizDocumentToHtml(strFile, DocFormatTextDocumentType, strHtml))
            return false;
        WizGetBodyContentFromHtml(strHtml, true);
        addAttach = true;
    }
    else if (webExtList.contains(docType))
    {
        if (!wizDocumentToHtml(strFile, WebArchiveTextDocumentType, strHtml))
            return false;
        //qDebug() << strHtml;
        containsImage = true;
        addAttach = false;
    }
#endif
    else
    {
        addAttach = true;
    }

    QString strTitle = Utils::WizMisc::extractFileName(strFile);

    WizNoteManager manager(m_dbMgr);
    WIZDOCUMENTDATA doc;
    if (isMarkdown)
        doc.strType = "lite/markdown";
    const QString strImportFile = isMarkdown ? strNoteHtmlFile : strFile;
    bool ret = manager.createNote(doc, strKbGUID, strTitle, strHtml, strImportFile, strLocation, tag);
    if (!ret)
    {
        if (isMarkdown)
            QDir(strTempFolder).removeRecursively();
        qCritical() << "create note faile : " << strTitle;
        return false;
    }

    WizDatabase& db = m_dbMgr.db(strKbGUID);
    if (isMarkdown)
        QDir(strTempFolder).removeRecursively();
    if (addAttach)
    {
        WIZDOCUMENTATTACHMENTDATA attach;
        if (!db.addAttachment(doc, strFile, attach))
        {
            qWarning() << "add attachment failed , " << strFile;
        }
    }
    else if (containsImage)
    {
        //为了提取和file路径相关联的图片，在创建之后更新笔记内容
        db.updateDocumentData(doc, strHtml, strFile, 0);
    }

    return true;
}
