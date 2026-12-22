#ifndef WIZ_SERVER_SYNC_ADAPTER_H
#define WIZ_SERVER_SYNC_ADAPTER_H

#include "sync/NoteSyncAdapter.h"

class WizDatabaseManager;
class WizDatabase;
struct WIZDOCUMENTDATA;

/**
 * Concrete NoteSyncAdapter backed by the existing WizDatabaseManager/wizserver store.
 */
class WizServerSyncAdapter : public NoteSyncAdapter
{
public:
    explicit WizServerSyncAdapter(WizDatabaseManager& dbMgr, const QString& kbGuid = QString());

    QStringList listCategories() override;
    QVector<NoteSyncMeta> listNotes(const QString& category, qint64 sinceVersion = 0) override;
    NoteSyncPayload fetchNote(const QString& id) override;
    NoteSyncSaveResult saveNote(const QString& id,
                                const NoteSyncMeta& meta,
                                const QString& markdown,
                                qint64 baseModifiedMs) override;
    QString uploadAsset(const QString& noteId,
                        const QString& filename,
                        const QByteArray& bytes,
                        const QString& mimeType = QStringLiteral("application/octet-stream")) override;
    bool deleteNote(const QString& id) override;

private:
    WizDatabase& database() const;
    static NoteSyncMeta toSyncMeta(const WIZDOCUMENTDATA& doc);
    static QString wrapMarkdownAsHtml(const QString& title, const QString& markdown);

    WizDatabaseManager& m_dbMgr;
    QString m_kbGuid;
};

#endif // WIZ_SERVER_SYNC_ADAPTER_H
