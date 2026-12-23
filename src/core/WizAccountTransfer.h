#ifndef WIZ_ACCOUNT_TRANSFER_H
#define WIZ_ACCOUNT_TRANSFER_H

#include <QString>
#include <QStringList>
#include <QVector>

class WizDatabase;
struct WIZDOCUMENTDATA;

struct WizLocalAccountInfo
{
    QString folderName;
    QString userId;
    QString serverUrl;

    QString displayName() const
    {
        if (!userId.isEmpty() && !serverUrl.isEmpty())
            return QStringLiteral("%1 (%2)").arg(userId, serverUrl);
        if (!userId.isEmpty())
            return userId;
        return folderName;
    }
};

namespace WizAccountTransfer
{
    /**
     * Lists local accounts under Utils::WizPathResolve::dataStorePath() that contain
     * an initialized `data/index.db`, excluding `excludeAccountFolder`.
     */
    QVector<WizLocalAccountInfo> listLocalAccounts(const QString& excludeAccountFolder);

    /**
     * Opens the target account's private WizDatabase temporarily and returns all folder locations.
     */
    bool listAccountFolders(const QString& targetAccountFolder, QStringList& outLocations, QString* outError = nullptr);

    /**
     * Copies or moves a single note (including HTML/Markdown, embedded index_files/ resources,
     * and attachments) from `srcDb` into `targetAccountFolder` at `targetLocation`.
     */
    bool transferDocument(WizDatabase& srcDb,
                          const WIZDOCUMENTDATA& doc,
                          const QString& targetAccountFolder,
                          const QString& targetLocation,
                          bool removeSource,
                          QString* outError = nullptr);

    /**
     * Copies or moves a batch of notes from `srcDb` into `targetAccountFolder` at `targetLocation`,
     * opening and closing the target SQLite database only once.
     */
    bool transferDocuments(WizDatabase& srcDb,
                           const QVector<WIZDOCUMENTDATA>& docs,
                           const QString& targetAccountFolder,
                           const QString& targetLocation,
                           bool removeSource,
                           int* outTransferredCount = nullptr,
                           QString* outError = nullptr);

    /**
     * Copies or moves an entire folder tree (preserving relative subfolder structure)
     * from `srcDb` at `srcLocation` into `targetAccountFolder` under `targetParentLocation`.
     */
    bool transferFolder(WizDatabase& srcDb,
                        const QString& srcLocation,
                        const QString& targetAccountFolder,
                        const QString& targetParentLocation,
                        bool removeSource,
                        int* outTransferredCount = nullptr,
                        QString* outError = nullptr);
}

#endif // WIZ_ACCOUNT_TRANSFER_H
