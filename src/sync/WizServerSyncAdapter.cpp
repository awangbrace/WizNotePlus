#include "sync/WizServerSyncAdapter.h"

#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QRegularExpression>

#include "database/WizDatabase.h"
#include "database/WizDatabaseManager.h"
#include "share/WizMisc.h"

WizServerSyncAdapter::WizServerSyncAdapter(WizDatabaseManager& dbMgr, const QString& kbGuid)
    : m_dbMgr(dbMgr)
    , m_kbGuid(kbGuid)
{
}

WizDatabase& WizServerSyncAdapter::database() const
{
    return m_dbMgr.db(m_kbGuid);
}

NoteSyncMeta WizServerSyncAdapter::toSyncMeta(const WIZDOCUMENTDATA& doc)
{
    NoteSyncMeta meta;
    meta.id = doc.strGUID;
    meta.title = doc.strTitle;
    meta.category = doc.strLocation;
    meta.isMarkdown = doc.strTitle.endsWith(QStringLiteral(".md"), Qt::CaseInsensitive);
    const qint64 dataModMs = doc.tDataModified.isValid() ? doc.tDataModified.toMSecsSinceEpoch() : 0;
    const qint64 modMs = doc.tModified.isValid() ? doc.tModified.toMSecsSinceEpoch() : 0;
    meta.modifiedMs = dataModMs > 0 ? dataModMs : modMs;
    meta.version = dataModMs;
    return meta;
}

QString WizServerSyncAdapter::wrapMarkdownAsHtml(const QString& title, const QString& markdown)
{
    auto escapeHtml = [](const QString& text) {
        QString out = text;
        out.replace(QLatin1Char('&'), QStringLiteral("&amp;"));
        out.replace(QLatin1Char('<'), QStringLiteral("&lt;"));
        out.replace(QLatin1Char('>'), QStringLiteral("&gt;"));
        out.replace(QLatin1Char('"'), QStringLiteral("&quot;"));
        return out;
    };

    QString normalized = markdown;
    normalized.replace(QStringLiteral("\r\n"), QStringLiteral("\n"));
    normalized.replace(QLatin1Char('\r'), QLatin1Char('\n'));

    const QStringList lines = normalized.split(QLatin1Char('\n'));
    QStringList bodyLines;
    bodyLines.reserve(lines.size());
    for (const QString& line : lines)
    {
        bodyLines.append(line.isEmpty()
                             ? QStringLiteral("<div><br/></div>")
                             : QStringLiteral("<div>") + escapeHtml(line) + QStringLiteral("</div>"));
    }

    return QStringLiteral("<!DOCTYPE html>\n<html>\n<head>\n<meta charset=\"utf-8\"/>\n<title>")
            + escapeHtml(title)
            + QStringLiteral("</title>\n</head>\n<body>\n")
            + bodyLines.join(QLatin1Char('\n'))
            + QStringLiteral("\n</body>\n</html>");
}

QStringList WizServerSyncAdapter::listCategories()
{
    CWizStdStringArray arrayLocation;
    database().getAllLocations(arrayLocation);
    QStringList result;
    result.reserve(static_cast<int>(arrayLocation.size()));
    for (const CString& loc : arrayLocation)
    {
        result.append(loc);
    }
    return result;
}

QVector<NoteSyncMeta> WizServerSyncAdapter::listNotes(const QString& category, qint64 sinceVersion)
{
    CWizDocumentDataArray arrayDocs;
    if (category.isEmpty())
    {
        database().getAllDocuments(arrayDocs);
    }
    else
    {
        database().getDocumentsByLocation(category, arrayDocs, false);
    }

    QVector<NoteSyncMeta> result;
    result.reserve(static_cast<int>(arrayDocs.size()));
    for (const WIZDOCUMENTDATA& doc : arrayDocs)
    {
        NoteSyncMeta meta = toSyncMeta(doc);
        if (sinceVersion <= 0 || meta.version >= sinceVersion || meta.modifiedMs >= sinceVersion)
        {
            result.append(meta);
        }
    }
    return result;
}

NoteSyncPayload WizServerSyncAdapter::fetchNote(const QString& id)
{
    NoteSyncPayload payload;
    WIZDOCUMENTDATA doc;
    if (!database().documentFromGuid(id, doc))
    {
        return payload;
    }
    payload.meta = toSyncMeta(doc);
    QString htmlFile;
    QString html;
    if (database().documentToTempHtmlFile(doc, htmlFile))
    {
        WizLoadUnicodeTextFromFile(htmlFile, html);
    }
    payload.markdown = html;

    QRegularExpression assetRe(QStringLiteral("index_files/[^\\s)\"']+"));
    QRegularExpressionMatchIterator it = assetRe.globalMatch(html);
    while (it.hasNext())
    {
        const QString asset = it.next().captured(0);
        if (!payload.assets.contains(asset))
        {
            payload.assets.append(asset);
        }
    }
    return payload;
}

NoteSyncSaveResult WizServerSyncAdapter::saveNote(const QString& id,
                                                  const NoteSyncMeta& meta,
                                                  const QString& markdown,
                                                  qint64 baseModifiedMs)
{
    NoteSyncSaveResult result;
    WIZDOCUMENTDATA existing;
    const bool found = database().documentFromGuid(id, existing);
    if (found && baseModifiedMs > 0 && existing.tDataModified.isValid())
    {
        const qint64 remoteMs = existing.tDataModified.toMSecsSinceEpoch();
        if (remoteMs > baseModifiedMs)
        {
            result.status = NoteSyncSaveResult::Conflict;
            result.baseModifiedMs = baseModifiedMs;
            result.remoteModifiedMs = remoteMs;
            result.savedMeta = toSyncMeta(existing);
            return result;
        }
    }

    const QString html = meta.isMarkdown ? wrapMarkdownAsHtml(meta.title, markdown) : markdown;
    if (found)
    {
        existing.strTitle = meta.title;
        if (!meta.category.isEmpty())
            existing.strLocation = meta.category;
        database().updateDocumentData(existing, html, QString(), 0);
        result.status = NoteSyncSaveResult::Saved;
        result.savedMeta = toSyncMeta(existing);
    }
    else
    {
        WIZDOCUMENTDATA created;
        database().createDocumentAndInit(html, QString(), 0, meta.title, meta.title,
                                         meta.category, QString(), created);
        result.status = NoteSyncSaveResult::Saved;
        result.savedMeta = toSyncMeta(created);
    }
    return result;
}

QString WizServerSyncAdapter::uploadAsset(const QString& noteId,
                                          const QString& filename,
                                          const QByteArray& bytes,
                                          const QString& mimeType)
{
    Q_UNUSED(noteId);
    Q_UNUSED(mimeType);
    const QString safeName = QFileInfo(filename).fileName();
    Q_UNUSED(bytes);
    return QStringLiteral("index_files/") + safeName;
}

bool WizServerSyncAdapter::deleteNote(const QString& id)
{
    return database().deleteDocumentFromLocal(id);
}
