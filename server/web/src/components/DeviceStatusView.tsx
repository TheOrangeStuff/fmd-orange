import { useTranslation } from 'react-i18next';
import type { DeviceStatus } from '@/lib/api';
import { formatDateTime } from '@/utils/date';

interface DeviceStatusViewProps {
  isOnline: boolean | null;
  status: DeviceStatus | null;
}

const gigabytes = (bytes: number) => (bytes / 1e9).toFixed(0);

export const DeviceStatusView = ({ isOnline, status }: DeviceStatusViewProps) => {
  const { t } = useTranslation('dashboard');

  const describeNetwork = (s: DeviceStatus) => {
    const signal = s.signalLevel === undefined ? undefined : `${s.signalLevel}/4`;
    const details = {
      wifi: [s.wifiSsid],
      cellular: [s.operator, signal],
      other: [],
      none: [],
    }[s.network];
    return [t(`status.network_${s.network}`), ...details].filter(Boolean).join(' ');
  };

  return (
    <div className="mb-3 space-y-1 text-sm text-gray-900 dark:text-white">
      {isOnline !== null && (
        <div className={isOnline ? 'text-fmd-green font-semibold' : 'font-semibold text-red-600'}>
          {t(isOnline ? 'status.online' : 'status.offline')}
        </div>
      )}
      {status && (
        <>
          <div>
            {status.model}, Android {status.androidVersion}
          </div>
          <div>
            {t('battery')}: {status.battery}%{status.charging && ` (${t('status.charging')})`}
            {status.batteryTempC !== undefined && `, ${status.batteryTempC.toFixed(0)} °C`}
          </div>
          <div>{describeNetwork(status)}</div>
          <div>
            {t('status.storage', {
              free: gigabytes(status.storageFreeBytes),
              total: gigabytes(status.storageTotalBytes),
            })}
          </div>
          <div>
            {t('status.booted')}: {formatDateTime(status.bootTime)}
          </div>
          <div className="text-xs text-gray-500 dark:text-gray-300">
            {t('status.reported')}: {formatDateTime(status.date)}
          </div>
        </>
      )}
    </div>
  );
};
