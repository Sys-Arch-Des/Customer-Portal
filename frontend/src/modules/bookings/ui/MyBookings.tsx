import { useRecentCheckout } from '../hooks/useRecentCheckout';
import { useState } from 'react';
import { useBookingUpdates } from '../hooks/useBookingUpdates';
import { checkoutService, type Stay } from '../services/checkoutService';
import { Action, ActionLink, Notice } from './BookingParts';
import { stayDates, statusLabel } from './format';

const groups = {
  PENDING_AND_ACTIVE: 'Pending and Active',
  NOT_REVIEWED: 'Not Reviewed',
  PAST: 'Past',
};

export function MyBookings() {
  const [group, select] = useState<Stay['group']>('PENDING_AND_ACTIVE');
  const { data, loading, failed, refresh } = useBookingUpdates(checkoutService.stays);
  const paymentId = useRecentCheckout(data);
  const stays = data?.filter(stay => stay.group === group);
  return <>
    <header className="stay-intro bk-intro">
      <h1>My bookings</h1>
      <p>Check your reservation, manage a stay or leave a review.</p>
    </header>
    <div className="bk-single bk-single--wide">
      {paymentId && <Notice title="Unfinished checkout" tone="warning"
        actions={<ActionLink to={'/payments/' + encodeURIComponent(paymentId)} primary>Review payment</ActionLink>}>
        Your last checkout has no confirmed reservation. Check its status before paying again.
      </Notice>}
      <div className="bk-groups" role="group" aria-label="Booking groups">
        {(Object.keys(groups) as Stay['group'][]).map(key =>
          <button type="button" key={key} aria-pressed={group === key} onClick={() => select(key)}>
            {groups[key]} {data && <span>{data.filter(item => item.group === key).length}</span>}
          </button>)}
      </div>
      {loading && <p role="status">Updating bookings…</p>}
      {failed && <Notice title="We couldn’t load your bookings" tone="danger" role="alert"
        actions={<Action onPress={refresh}>Try again</Action>}>Check your connection and try again.</Notice>}
      {stays?.length === 0 && <Notice title="No bookings in this group" role="status"
        actions={<ActionLink to="/search">Find a stay</ActionLink>}>Choose another group to see your other stays.</Notice>}
      {stays?.map(stay => <article className="bk-stay" key={stay.orderId}>
        <div>
          <h2>{stay.providerName || 'Your stay'}</h2>
          <p>{stayDates(stay.checkIn, stay.checkOut)}</p>
          <p>Order · {statusLabel(stay.orderStatus)} &nbsp; Reservation · {statusLabel(stay.reservationStatus, 'Not created')}</p>
        </div>
        <div className="bk-actions">
          <ActionLink to={'/bookings/' + encodeURIComponent(stay.orderId)}>View details</ActionLink>
          {group === 'NOT_REVIEWED' && <ActionLink to="/reviews/new" primary>Write a review</ActionLink>}
        </div>
      </article>)}
      {data && <div><Action loading={loading} onPress={refresh}>Refresh bookings</Action></div>}
    </div>
  </>;
}
