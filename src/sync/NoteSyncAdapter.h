#ifndef WIZ_NOTE_SYNC_ADAPTER_H
#define WIZ_NOTE_SYNC_ADAPTER_H

#include <QByteArray>
#include <QString>
#include <QStringList>
#include <QVector>
#include <QtGlobal>

/**
 * Sync adapter abstraction defined in doc/STANDARD_MARKDOWN_SPEC.md §6.2.
 *
 * Keeps the editor, local SQLite cache, folder tree, and search decoupled from
 * the underlying backend protocol (wizserver, WebDAV/S3, or a future pure
 * Markdown sync service).
 */
struct NoteSyncMeta
{
    QString id;
    QString title;
    QString category;
    bool isMarkdown = false;
    qint64 modifiedMs = 0;
    qint64 version = 0;
};

struct NoteSyncPayload
{
    NoteSyncMeta meta;
    QString markdown;
    QStringList assets;
};

struct NoteSyncSaveResult
{
    enum Status
    {
        Saved,
        Conflict
    };

    Status status = Saved;
    NoteSyncMeta savedMeta;
    qint64 baseModifiedMs = 0;
    qint64 remoteModifiedMs = 0;
};

class NoteSyncAdapter
{
public:
    virtual ~NoteSyncAdapter() = default;

    virtual QStringList listCategories() = 0;
    virtual QVector<NoteSyncMeta> listNotes(const QString& category, qint64 sinceVersion = 0) = 0;
    virtual NoteSyncPayload fetchNote(const QString& id) = 0;
    virtual NoteSyncSaveResult saveNote(const QString& id,
                                        const NoteSyncMeta& meta,
                                        const QString& markdown,
                                        qint64 baseModifiedMs) = 0;
    virtual QString uploadAsset(const QString& noteId,
                                const QString& filename,
                                const QByteArray& bytes,
                                const QString& mimeType = QStringLiteral("application/octet-stream")) = 0;
    virtual bool deleteNote(const QString& id) = 0;
};

#endif // WIZ_NOTE_SYNC_ADAPTER_H
