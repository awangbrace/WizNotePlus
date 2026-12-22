#ifndef WIZ_ACCOUNT_TRANSFER_DIALOG_H
#define WIZ_ACCOUNT_TRANSFER_DIALOG_H

#include <QDialog>
#include <QString>

class QComboBox;
class QRadioButton;

class WizAccountTransferDialog : public QDialog
{
    Q_OBJECT

public:
    WizAccountTransferDialog(const QString& sourceSummary,
                             const QString& excludeAccountFolder,
                             QWidget* parent = nullptr);

    QString targetAccountFolder() const;
    QString targetLocation() const;
    bool isMoveMode() const;
    bool hasAvailableAccounts() const;

private Q_SLOTS:
    void onTargetAccountChanged(int index);

private:
    QComboBox* m_comboAccount = nullptr;
    QComboBox* m_comboFolder = nullptr;
    QRadioButton* m_radioCopy = nullptr;
    QRadioButton* m_radioMove = nullptr;
};

#endif // WIZ_ACCOUNT_TRANSFER_DIALOG_H
