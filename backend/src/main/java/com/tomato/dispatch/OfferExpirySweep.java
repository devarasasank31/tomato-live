package com.tomato.dispatch;

import com.tomato.order.OrderEvent;
import com.tomato.order.OrderEventRepository;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Expires offers nobody answered within {@code offer-ttl-seconds} and puts the
 * order back into dispatch for the next round.
 *
 * <p>The expiry write is a conditional UPDATE ({@code ... AND status = 'PENDING'}),
 * so it can never overwrite a concurrent acceptance: whoever commits second simply
 * updates zero rows. The follow-up event and outbox row are written in the same
 * transaction, so an expired offer always leads to a re-dispatch.
 */
@Component
public class OfferExpirySweep {

    private static final Logger log = LoggerFactory.getLogger(OfferExpirySweep.class);

    private final RiderOfferRepository offerRepository;
    private final OrderEventRepository eventRepository;
    private final OutboxWriter outboxWriter;
    private final TransactionTemplate transactionTemplate;

    public OfferExpirySweep(RiderOfferRepository offerRepository,
                            OrderEventRepository eventRepository, OutboxWriter outboxWriter,
                            org.springframework.transaction.PlatformTransactionManager transactionManager) {
        this.offerRepository = offerRepository;
        this.eventRepository = eventRepository;
        this.outboxWriter = outboxWriter;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelay = 1000)
    public void sweep() {
        sweepOnce();
    }

    /**
     * One sweep pass. Each offer is handled in its own transaction; a lost race
     * against an acceptance (zero rows updated) is skipped entirely.
     *
     * @return the number of offers expired by this pass
     */
    public int sweepOnce() {
        List<RiderOffer> expired = offerRepository.findByStatusAndExpiresAtBefore(
                RiderOffer.Status.PENDING, Instant.now());
        int expiredCount = 0;
        for (RiderOffer offer : expired) {
            Boolean won = transactionTemplate.execute(status -> {
                if (offerRepository.expireIfPending(offer.getId(), Instant.now()) == 0) {
                    return false; // accepted or otherwise answered concurrently
                }
                eventRepository.save(new OrderEvent(offer.getOrderId(),
                        OrderEvent.Type.OFFER_EXPIRED, null, null, "SYSTEM", null,
                        "Offer " + offer.getId() + " expired without a response"));
                // Back into dispatch: same attempt number the expired offer carried,
                // so the next round is attempt + 1 and the total stays bounded.
                outboxWriter.append(DispatchTypes.ORDER_READY_FOR_DISPATCH,
                        offer.getOrderId(),
                        DispatchPayloads.readyForDispatch(offer.getOrderId(),
                                offer.getAttempt()),
                        Instant.now());
                return true;
            });
            if (Boolean.TRUE.equals(won)) {
                expiredCount++;
                log.info("offer {} expired; re-dispatching order {}", offer.getId(),
                        offer.getOrderId());
            }
        }
        return expiredCount;
    }
}
