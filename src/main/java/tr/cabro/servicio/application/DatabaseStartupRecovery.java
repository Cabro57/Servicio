package tr.cabro.servicio.application;

import lombok.extern.slf4j.Slf4j;
import tr.cabro.servicio.application.component.AppSplashScreen;
import tr.cabro.servicio.database.BackupManager;
import tr.cabro.servicio.database.DatabaseManager;
import tr.cabro.servicio.database.RemoteDatabaseRejectedException;
import tr.cabro.servicio.database.RemoteDatabaseUnavailableException;
import tr.cabro.servicio.i18n.Messages;
import tr.cabro.servicio.model.enums.DatabaseMode;
import tr.cabro.servicio.settings.AppConfig;
import tr.cabro.servicio.settings.AppSettings;

import javax.swing.*;
import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * Açılışta veritabanını açar; uzak sunucu kullanılamıyorsa ya da reddediyorsa operatöre yol gösterir:
 * yeniden dene, yerel moda dön ya da çık. Yerel moda dönüşte yerel veritabanı varsa o kullanılır; yoksa
 * son yedekten kurmak önerilir.
 * <p>
 * Bu noktada henüz hiçbir pencere ve tema yok (raven.modal pencere ister), bu yüzden
 * {@link ApplicationBootstrap} gibi burada da bilinçli olarak {@link JOptionPane} kullanılır.
 */
@Slf4j
public final class DatabaseStartupRecovery {

    private enum Choice { RETRY, LOCAL, EXIT }

    private DatabaseStartupRecovery() {
    }

    /** {@link DatabaseManager#initialize()} çağırır; uzak mod hatalarında operatöre sorar. */
    public static void initialize(AppSplashScreen splash) {
        while (true) {
            try {
                DatabaseManager.initialize();
                return;
            } catch (RemoteDatabaseUnavailableException e) {
                handle(splash, e.getMessage(), true);
            } catch (RemoteDatabaseRejectedException e) {
                handle(splash, e.getMessage(), false);
            }
        }
    }

    private static void handle(AppSplashScreen splash, String reason, boolean canRetry) {
        Choice choice = ask(splash, reason, canRetry);
        switch (choice) {
            case RETRY -> splash.updateMessage(Messages.get("startup.database.retrying"));
            case LOCAL -> returnToLocal(splash);
            case EXIT -> {
                log.info("Uzak veritabanı kullanılamadığı için kullanıcı çıkışı seçti.");
                System.exit(0);
            }
        }
    }

    private static Choice ask(AppSplashScreen splash, String reason, boolean canRetry) {
        String host = AppSettings.get().getDatabase().getHost();
        String retry = Messages.get("startup.database.retry");
        String local = Messages.get("startup.database.local");
        String exit = Messages.get("startup.database.exit");
        Object[] options = canRetry ? new Object[]{retry, local, exit} : new Object[]{local, exit};
        // Açılış ekranı üstte kalıp iletişim kutusunu örtmesin
        splash.setVisible(false);
        try {
            int picked = JOptionPane.showOptionDialog(null,
                    Messages.get(canRetry ? "startup.database.unavailable" : "startup.database.rejected", host, reason),
                    Messages.get("startup.database.title"),
                    JOptionPane.DEFAULT_OPTION, JOptionPane.ERROR_MESSAGE, null, options, options[0]);
            if (picked < 0) return Choice.EXIT;
            Object chosen = options[picked];
            if (chosen == retry) return Choice.RETRY;
            if (chosen == local) return Choice.LOCAL;
            return Choice.EXIT;
        } finally {
            splash.setVisible(true);
        }
    }

    /** Yapılandırmayı yerel moda alır; yerel veritabanı yoksa son yedekten kurmayı önerir. */
    private static void returnToLocal(AppSplashScreen splash) {
        AppConfig.Database cfg = AppSettings.get().getDatabase();
        cfg.setMode(DatabaseMode.LOCAL);
        AppSettings.save();
        log.warn("Uzak veritabanı kullanılamadı; yerel moda dönüldü (config.json güncellendi).");

        if (DatabaseManager.databaseFile().exists()) return;

        List<BackupManager.Entry> backups = BackupManager.listAll();
        if (backups.isEmpty()) {
            JOptionPane.showMessageDialog(null, Messages.get("startup.database.noLocalNoBackup"),
                    Messages.get("startup.database.title"), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        BackupManager.Entry latest = backups.get(0);
        splash.setVisible(false);
        int answer;
        try {
            answer = JOptionPane.showConfirmDialog(null,
                    Messages.get("startup.database.restoreLatest", latest.file().getName(),
                            latest.createdAt().format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"))),
                    Messages.get("startup.database.title"), JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
        } finally {
            splash.setVisible(true);
        }
        if (answer != JOptionPane.YES_OPTION) return;
        try {
            BackupManager.restoreIntoMissingDatabase(latest.file());
        } catch (IOException | RuntimeException ex) {
            log.error("Son yedekten yerel veritabanı kurulamadı", ex);
            JOptionPane.showMessageDialog(null, Messages.get("startup.database.restoreFailed", ex.getMessage()),
                    Messages.get("startup.database.title"), JOptionPane.ERROR_MESSAGE);
        }
    }
}
