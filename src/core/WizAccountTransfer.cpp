#include "core/WizAccountTransfer.h"

#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QSettings>
#include <QTemporaryDir>

#include "database/WizDatabase.h"
#include "share/WizMisc.h"
#include "utils/WizPathResolve.h"

namespace
{
    QString normalizeLocation(const QString& loc)
    {
        QString out = loc.trimmed();
        if (out.isEmpty())
            return QStringLiteral("/My Notes/");
        if (!out.startsWith(QLatin1Char('/')))
            out.prepend(QLatin1Char('/'));
        if (!out.endsWith(QLatin1Char('/')))
            out.append(QLatin1Char('/'));
        while (out.contains(QStringLiteral("//")))
            out.replace(QStringLiteral("//"), QStringLiteral("/"));
        return out;
    }

    QString lastFolderSegment(const QString& loc)
    {
        QString normalized = normalizeLocation(loc);
        normalized.chop(1); // remove trailing '/'
        const int idx = normalized.lastIndexOf(QLatin1Char('/'));
        return idx >= 0 ? normalized.mid(idx + 1) : normalized;
    }

    bool copySingleDocumentIntoOpenDb(WizDatabase& srcDb,
                                      WizDatabase& targetDb,
                                      const WIZDOCUMENTDATA& doc,
                                      const QString& targetLocation,
                                      QString* outError)
    {
        QTemporaryDir tempDir;
        if (!tempDir.isValid())
        {
            if (outError)
                *outError = QObject::tr("Failed to create temporary directory for note transfer.");
            return false;
        }

        QString strHtml;
        const QString extractDir = tempDir.path() + QLatin1Char('/');
        const bool extracted = srcDb.extractZiwFileToFolder(doc, extractDir);
        const QString indexHtmlPath = extractDir + QStringLiteral("index.html");
        if (extracted && QFileInfo::exists(indexHtmlPath))
        {
            WizLoadUnicodeTextFromFile(indexHtmlPath, strHtml);
        }
        else
        {
            QString tempHtmlFile;
            if (srcDb.documentToTempHtmlFile(doc, tempHtmlFile))
            {
                WizLoadUnicodeTextFromFile(tempHtmlFile, strHtml);
            }
        }

        WIZDOCUMENTDATA newDoc;
        if (!targetDb.createDocumentAndInit(
                    strHtml,
                    QString(),
                    0,
                    doc.strTitle,
                    doc.strTitle,
                    normalizeLocation(targetLocation),
                    doc.strURL,
                    newDoc))
        {
            if (outError)
                *outError = QObject::tr("Failed to create note in target account: %1").arg(doc.strTitle);
            return false;
        }

        // Preserve extracted resources (e.g., index_files/*) if present.
        if (extracted && QFileInfo::exists(indexHtmlPath))
        {
            targetDb.compressFolderToZiwFile(newDoc, extractDir);
        }

        // Copy attachments if available locally.
        CWizDocumentAttachmentDataArray attachments;
        if (srcDb.getDocumentAttachments(doc.strGUID, attachments))
        {
            for (const WIZDOCUMENTATTACHMENTDATA& att : attachments)
            {
                const QString srcAttFile = srcDb.getAttachmentFileName(att.strGUID);
                if (!srcAttFile.isEmpty() && QFileInfo::exists(srcAttFile))
                {
                    WIZDOCUMENTATTACHMENTDATA newAtt;
                    targetDb.addAttachment(newDoc, srcAttFile, newAtt);
                }
            }
        }

        return true;
    }
}

namespace WizAccountTransfer
{
    QVector<WizLocalAccountInfo> listLocalAccounts(const QString& excludeAccountFolder)
    {
        QVector<WizLocalAccountInfo> result;
        const QString storePath = Utils::WizPathResolve::dataStorePath();
        QDir rootDir(storePath);
        const QStringList entries = rootDir.entryList(QDir::Dirs | QDir::NoDotAndDotDot, QDir::Name);
        for (const QString& folder : entries)
        {
            if (folder == excludeAccountFolder)
                continue;
            const QString dbPath = rootDir.filePath(folder + QStringLiteral("/data/index.db"));
            if (!QFileInfo::exists(dbPath))
                continue;

            WizLocalAccountInfo info;
            info.folderName = folder;
            const QString iniPath = rootDir.filePath(folder + QStringLiteral("/wiznote.ini"));
            if (QFileInfo::exists(iniPath))
            {
                QSettings ini(iniPath, QSettings::IniFormat);
                info.userId = ini.value(QStringLiteral("Common/UserId")).toString();
                if (info.userId.isEmpty())
                    info.userId = ini.value(QStringLiteral("UserId")).toString();
                info.serverUrl = ini.value(QStringLiteral("Common/Server")).toString();
            }
            result.append(info);
        }
        return result;
    }

    bool listAccountFolders(const QString& targetAccountFolder, QStringList& outLocations, QString* outError)
    {
        outLocations.clear();
        WizDatabase targetDb;
        if (!targetDb.open(targetAccountFolder))
        {
            if (outError)
                *outError = QObject::tr("Failed to open target account database: %1").arg(targetAccountFolder);
            return false;
        }

        CWizStdStringArray locations;
        targetDb.getAllLocations(locations);
        for (const CString& loc : locations)
        {
            outLocations.append(normalizeLocation(loc));
        }
        if (outLocations.isEmpty())
            outLocations.append(QStringLiteral("/My Notes/"));
        outLocations.removeDuplicates();
        outLocations.sort();
        targetDb.close();
        return true;
    }

    bool transferDocument(WizDatabase& srcDb,
                          const WIZDOCUMENTDATA& doc,
                          const QString& targetAccountFolder,
                          const QString& targetLocation,
                          bool removeSource,
                          QString* outError)
    {
        QVector<WIZDOCUMENTDATA> docs;
        docs.append(doc);
        int count = 0;
        return transferDocuments(srcDb, docs, targetAccountFolder, targetLocation, removeSource, &count, outError)
                && count == 1;
    }

    bool transferDocuments(WizDatabase& srcDb,
                           const QVector<WIZDOCUMENTDATA>& docs,
                           const QString& targetAccountFolder,
                           const QString& targetLocation,
                           bool removeSource,
                           int* outTransferredCount,
                           QString* outError)
    {
        if (outTransferredCount)
            *outTransferredCount = 0;
        if (docs.isEmpty())
            return true;

        WizDatabase targetDb;
        if (!targetDb.open(targetAccountFolder))
        {
            if (outError)
                *outError = QObject::tr("Failed to open target account database: %1").arg(targetAccountFolder);
            return false;
        }

        int count = 0;
        bool allOk = true;
        QVector<WIZDOCUMENTDATA> transferredDocs;
        transferredDocs.reserve(docs.size());
        for (const WIZDOCUMENTDATA& doc : docs)
        {
            QString docErr;
            if (copySingleDocumentIntoOpenDb(srcDb, targetDb, doc, targetLocation, &docErr))
            {
                ++count;
                if (removeSource)
                    transferredDocs.append(doc);
            }
            else
            {
                allOk = false;
                if (outError && outError->isEmpty())
                    *outError = docErr;
            }
        }
        targetDb.close();

        if (removeSource)
        {
            for (const WIZDOCUMENTDATA& doc : transferredDocs)
            {
                WizDocument wizDoc(srcDb, doc);
                wizDoc.Delete();
            }
        }

        if (outTransferredCount)
            *outTransferredCount = count;
        return allOk;
    }

    bool transferFolder(WizDatabase& srcDb,
                        const QString& srcLocation,
                        const QString& targetAccountFolder,
                        const QString& targetParentLocation,
                        bool removeSource,
                        int* outTransferredCount,
                        QString* outError)
    {
        if (outTransferredCount)
            *outTransferredCount = 0;

        const QString normalizedSrc = normalizeLocation(srcLocation);
        const QString normalizedParent = normalizeLocation(targetParentLocation);
        const QString folderName = lastFolderSegment(normalizedSrc);
        const QString baseTarget = folderName.isEmpty()
                ? normalizedParent
                : normalizeLocation(normalizedParent + folderName + QLatin1Char('/'));

        CWizDocumentDataArray docs;
        srcDb.getDocumentsByLocation(normalizedSrc, docs, true);

        WizDatabase targetDb;
        if (!targetDb.open(targetAccountFolder))
        {
            if (outError)
                *outError = QObject::tr("Failed to open target account database: %1").arg(targetAccountFolder);
            return false;
        }

        int count = 0;
        bool allOk = true;
        for (const WIZDOCUMENTDATA& doc : docs)
        {
            const QString docLoc = normalizeLocation(doc.strLocation);
            QString relSub;
            if (docLoc.startsWith(normalizedSrc, Qt::CaseInsensitive))
                relSub = docLoc.mid(normalizedSrc.length());
            const QString destLoc = normalizeLocation(baseTarget + relSub);

            QString docErr;
            if (copySingleDocumentIntoOpenDb(srcDb, targetDb, doc, destLoc, &docErr))
            {
                ++count;
                if (removeSource)
                {
                    WizDocument wizDoc(srcDb, doc);
                    wizDoc.Delete();
                }
            }
            else
            {
                allOk = false;
                if (outError && outError->isEmpty())
                    *outError = docErr;
            }
        }

        targetDb.close();
        if (outTransferredCount)
            *outTransferredCount = count;
        return allOk;
    }
}
