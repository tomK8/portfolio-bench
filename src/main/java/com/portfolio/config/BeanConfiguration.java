package com.portfolio.config;

import com.portfolio.ExcelReportWriter;
import com.portfolio.adapter.CachingFxRateProvider;
import com.portfolio.application.CachedHistoricalFxRateProvider;
import com.portfolio.application.CatchUpService;
import com.portfolio.application.GiltYieldService;
import com.portfolio.adapter.CikRegistry;
import com.portfolio.adapter.CnbcGiltYieldFetcher;
import com.portfolio.adapter.EdgarEarningsFetcher;
import com.portfolio.adapter.EdgarFundamentalsFetcher;
import com.portfolio.adapter.EdgarXbrlFetcher;
import com.portfolio.adapter.FrankfurterFxClient;
import com.portfolio.adapter.GiltPriceFetcher;
import com.portfolio.adapter.AjBellFileRouter;
import com.portfolio.adapter.HoldingFileLocator;
import com.portfolio.adapter.NasdaqCompanyEarningsFetcher;
import com.portfolio.adapter.NasdaqEarningsFetcher;
import com.portfolio.adapter.SmtpAlertNotifier;
import com.portfolio.adapter.YahooPriceFetcher;
import com.portfolio.adapter.YahooQuoteSummaryFetcher;
import com.portfolio.adapter.YahooTickerMap;
import com.portfolio.application.*;
import com.portfolio.persistence.CashTransactionRepository;
import com.portfolio.application.EarningsService;
import com.portfolio.parser.AJBellCashStatementParser;
import com.portfolio.parser.AJBellOrdersParser;
import com.portfolio.parser.OrderParser;
import com.portfolio.parser.IIOrdersParser;
import com.portfolio.application.LadderService;
import com.portfolio.application.ShareClassRegistry;
import com.portfolio.application.OutlookService;
import com.portfolio.application.SwitchService;
import com.portfolio.parser.RothOrdersParser;
import com.portfolio.persistence.EarningsCalendarRepository;
import com.portfolio.persistence.EarningsPrintRepository;
import com.portfolio.persistence.InstrumentMappingRepository;
import com.portfolio.persistence.OperatingLineRepository;
import com.portfolio.persistence.OrderGroupRepository;
import com.portfolio.persistence.OrderHistoryRepository;
import com.portfolio.persistence.EarningsDateRepository;
import com.portfolio.domain.EventMoves;
import com.portfolio.domain.IndustryGroups;
import com.portfolio.domain.SectorClassifier;
import com.portfolio.domain.StyleClassifier;
import com.portfolio.persistence.DividendHistoryRepository;
import com.portfolio.persistence.FundamentalsRepository;
import com.portfolio.persistence.IntradayPriceRepository;
import com.portfolio.persistence.FxRateRepository;
import com.portfolio.persistence.JdbcConnectionFactory;
import com.portfolio.persistence.KeyValueStore;
import com.portfolio.persistence.OutlookMappingRepository;
import com.portfolio.persistence.PriceHistoryRepository;
import com.portfolio.persistence.SnapshotRepository;
import com.portfolio.persistence.ReminderRepository;
import com.portfolio.persistence.TradeNotesRepository;
import com.portfolio.persistence.WatchlistRepository;
import com.portfolio.port.AlertNotifier;
import com.portfolio.port.EarningsCalendarFeed;
import com.portfolio.port.EarningsCalendarProvider;
import com.portfolio.port.FxRateProvider;
import com.portfolio.port.GiltYieldFeed;
import com.portfolio.port.HistoricalFxRateProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * The only place outside the web layer that knows about Spring. Wires the
 * framework-agnostic adapters, repositories and application services as beans, so the
 * domain, adapter, persistence and application classes stay free of Spring annotations.
 *
 * <p>{@code portfolio.input-dir}, {@code portfolio.db-dir} and {@code portfolio.output-dir}
 * are overridable (blank = use the production defaults) — primarily so tests and
 * local runs can point at temporary directories instead of ~/Downloads and ~/Documents.
 */
@Configuration
public class BeanConfiguration {

    private static final Path DEFAULT_DB_DIR =
            Path.of(System.getProperty("user.home"), "Documents", "Investing");

    private static Path inputDir(String configured) {
        return configured.isBlank()
                ? Path.of(System.getProperty("user.home"), "Downloads")
                : Path.of(configured);
    }

    private static Path dbDir(String configured) {
        return configured.isBlank() ? DEFAULT_DB_DIR : Path.of(configured);
    }

    /** Live GBP FX rates, TTL-cached with stale-on-failure fallback (see the decorator). */
    @Bean
    public FxRateProvider fxRateProvider() {
        return new CachingFxRateProvider(new FrankfurterFxClient(), Duration.ofMinutes(15));
    }

    /**
     * Historical GBP FX, cached on disk. Published past rates never change, so the cache is
     * indefinitely valid and the API is touched only for an uncovered head or tail — which is what
     * stops a burst of tab clicks from timing Frankfurter out and silently zeroing every non-GBP
     * position on a window boundary. Every {@code fetchRateSeries} caller inherits this.
     */
    @Bean
    public CachedHistoricalFxRateProvider historicalFxRateProvider(FxRateRepository fxRateRepository) {
        return new CachedHistoricalFxRateProvider(fxRateRepository, new FrankfurterFxClient());
    }

    @Bean
    public FxRateRepository fxRateRepository(JdbcConnectionFactory jdbcConnectionFactory) {
        return new FxRateRepository(jdbcConnectionFactory);
    }

    @Bean
    public JdbcConnectionFactory jdbcConnectionFactory(@Value("${portfolio.db-dir:}") String dbDir) {
        return new JdbcConnectionFactory(dbDir(dbDir));
    }

    /**
     * Off-machine backup of the irreplaceable rows. Defaults into iCloud Drive's Documents
     * folder so the copy leaves the machine on its own — a backup that only ever sits on the
     * disk it is protecting is not one. Override with {@code portfolio.backup-dir}.
     */
    @Bean
    public BackupService backupService(JdbcConnectionFactory connections,
                                       @Value("${portfolio.backup-dir:}") String backupDir) {
        Path dir = backupDir.isBlank()
                ? Path.of(System.getProperty("user.home"), "Library", "Mobile Documents",
                          "com~apple~CloudDocs", "Documents")
                : Path.of(backupDir);
        return new BackupService(connections, dir);
    }

    @Bean
    public KeyValueStore keyValueStore(JdbcConnectionFactory connections) {
        return new KeyValueStore(connections.dbDir());
    }

    /**
     * Verdicts on symbols Yahoo has rejected. Stateless over the {@link KeyValueStore}, so the
     * fetch jobs that write them construct their own rather than churn the constructor every test
     * in the suite calls; this bean serves the readers.
     */
    @Bean
    public UnresolvedSymbols unresolvedSymbols(KeyValueStore keyValueStore) {
        return new UnresolvedSymbols(keyValueStore);
    }

    @Bean
    public SnapshotRepository snapshotRepository(JdbcConnectionFactory connections) {
        return new SnapshotRepository(connections);
    }

    @Bean
    public CashTransactionRepository cashTransactionRepository(JdbcConnectionFactory connections,
                                                               KeyValueStore keyValueStore) {
        return new CashTransactionRepository(connections, keyValueStore);
    }

    @Bean
    public PriceHistoryRepository priceHistoryRepository(JdbcConnectionFactory connections) {
        return new PriceHistoryRepository(connections);
    }

    @Bean
    public IntradayPriceRepository intradayPriceRepository(JdbcConnectionFactory connections) {
        return new IntradayPriceRepository(connections);
    }

    @Bean
    public FundamentalsRepository fundamentalsRepository(JdbcConnectionFactory connections) {
        return new FundamentalsRepository(connections);
    }

    @Bean
    public HoldingFileLocator holdingFileLocator(@Value("${portfolio.input-dir:}") String inputDir) {
        return new HoldingFileLocator(inputDir(inputDir));
    }

    /**
     * Tells the two AJ Bell accounts' cash statements and order exports apart. They are identical
     * in filename, header and format, so the only evidence is which account holds the instruments
     * a file names — read from the holdings exports, which do state their account. Shared by the
     * orders panel and the cash import so both route on one registry and one cache.
     */
    @Bean
    public AjBellFileRouter ajBellFileRouter(HoldingFileLocator holdingFileLocator) {
        return new AjBellFileRouter(holdingFileLocator);
    }

    @Bean
    public ExcelReportWriter excelReportWriter() {
        return new ExcelReportWriter();
    }

    @Bean
    public ManualPositionService manualPositionService(CashTransactionRepository cashTransactionRepository,
                                                      IntradayPriceRepository intradayPriceRepository,
                                                      PriceHistoryRepository priceHistoryRepository,
                                                      YahooTickerMap yahooTickerMap) {
        return new ManualPositionService(cashTransactionRepository, intradayPriceRepository,
                priceHistoryRepository, yahooTickerMap);
    }

    @Bean
    public PortfolioGatherer portfolioGatherer(FxRateProvider fxRateProvider,
                                               HoldingFileLocator holdingFileLocator,
                                               ManualPositionService manualPositionService,
                                               CashTransactionRepository cashTransactionRepository) {
        return new PortfolioGatherer(fxRateProvider, holdingFileLocator, manualPositionService,
                cashTransactionRepository);
    }

    @Bean
    public OpenOrdersService openOrdersService(HoldingFileLocator holdingFileLocator,
                                               FxRateProvider fxRateProvider,
                                               ExcelReportWriter excelReportWriter,
                                               IntradayPriceRepository intradayPriceRepository,
                                               PriceHistoryRepository priceHistoryRepository,
                                               YahooTickerMap yahooTickerMap,
                                               InstrumentMappingRepository instrumentMappingRepository,
                                               KeyValueStore keyValueStore,
                                               IntradayPriceFetchJob intradayPriceFetchJob,
                                               PriceFetchJob priceFetchJob,
                                               EarningsCalendarRepository earningsCalendarRepository,
                                               EarningsCalendarService earningsCalendarService,
                                               FundamentalsRepository fundamentalsRepository,
                                               DividendYieldService dividendYieldService,
                                               OrderHistoryRepository orderHistoryRepository,
                                               LadderService ladderService,
                                               SwitchService switchService,
                                               OrderFillReconciler orderFillReconciler,
                                               AjBellFileRouter ajBellFileRouter,
                                               @Value("${portfolio.output-dir:}") String outputDir) {
        Path dir = outputDir.isBlank()
                ? Path.of(System.getProperty("user.home"), "Documents")
                : Path.of(outputDir);
        // One AJ Bell orders parser per account, each claiming only the exports routed to it, so
        // the "newest supported file wins" lookup yields the newest export per account. Without the
        // split the dealing account's activeorders file — newer, because it was downloaded second —
        // would hide the SIPP's entirely, with nothing anywhere saying so.
        AJBellOrdersParser ajBellOrderNames = new AJBellOrdersParser(
                instrumentMappingRepository::loadAliases);
        List<OrderParser> ajBellOrders = AjBellFileRouter.accounts().stream()
                .map(account -> (OrderParser) new AJBellOrdersParser(
                        account, instrumentMappingRepository::loadAliases,
                        file -> ajBellFileRouter.accountFor(file, ajBellOrderNames::symbolsIn)))
                .toList();
        List<OrderParser> orderParsers = new java.util.ArrayList<>(ajBellOrders);
        orderParsers.add(new IIOrdersParser());
        orderParsers.add(new RothOrdersParser());
        return new OpenOrdersService(holdingFileLocator, orderParsers,
                fxRateProvider, excelReportWriter, dir,
                intradayPriceRepository, priceHistoryRepository, yahooTickerMap, keyValueStore,
                // Off-cycle quote warm for symbols whose feed is visibly behind. One daemon thread,
                // so a burst of tab clicks queues instead of racing Yahoo — and the panel never
                // waits on it: the fetched price appears on the next reload.
                warmOnBackgroundThread(intradayPriceFetchJob),
                // The pre-trade limit probe reaches for symbols nothing else in the app has ever
                // named, so their daily series — the volatility every probability is scaled by — can
                // be missing entirely. fetchSingleIfStale is the right depth: it skips a name whose
                // history is already current, so re-probing a held position costs no HTTP at all.
                backfillOnBackgroundThread(priceFetchJob),
                // Scheduled-event variance reads the cached earnings calendar and never fetches
                // inline: a date we don't have yields an unadjusted probability and a warning, not
                // an inferred date. The Earnings tab and the calendar warmer keep the cache filled.
                new OrderEventVariance(earningsCalendarRepository, yahooTickerMap,
                        new EventMoves(), warmCalendarOnBackgroundThread(earningsCalendarService)),
                // Forward dividend yields, netted off each class's total return to reach the price
                // drift the first passage actually wants. Read-only and already populated by
                // FundamentalsFetchJob for every held name — a symbol it has never seen prices at
                // the gross figure and says so, rather than blocking the panel on a fetch.
                fundamentalsRepository,
                // ...and the fallback for a name that publishes no dividend figure at all, derived
                // from its own payment history. HICL.L is the live case: without this it nets
                // nothing off an 8% class drift despite paying ~6%.
                dividendYieldService,
                // Annotations on each order, and the orders a broker has stopped listing. This
                // panel is the only writer, so it is also where retention runs.
                orderHistoryRepository,
                // The Ladders block. Injected into the orders service rather than the other way
                // round because ladders need orders priced and this is what prices them: intended
                // rungs go in as synthetic orders and come back through the same enrichment the
                // table's rows take, which is what makes "the same analytics" a fact rather than a
                // promise.
                ladderService,
                // The Share-class switches block, on exactly the same terms and for the same
                // reason: its buy leg is normally an intended one, and an intended leg is only as
                // good as the enrichment it comes back with.
                switchService,
                // Settles orders a broker stopped listing without saying what became of them,
                // against the trade they produced in the cash ledger. Here because this panel is
                // where an order is first filed as gone; the cash import calls the same service for
                // the opposite order of arrival.
                orderFillReconciler)
                // An activeorders file whose account cannot be established is claimed by neither AJ
                // Bell parser, so nothing above would ever mention it. Said here instead, on the
                // panel, rather than left to look like a broker with no resting orders.
                .withFileWarnings(() -> ajBellFileRouter.select(
                        holdingFileLocator.inputDir(),
                        AJBellOrdersParser::isAjBellOrdersFile,
                        ajBellOrderNames::symbolsIn).warnings());
    }

    /**
     * Reads what became of an order the broker never accounted for, out of the cash ledger.
     *
     * <p>Its own bean rather than something either caller owns, because both of them call it and
     * for symmetric reasons — the Open-orders panel when an order goes, the cash import when the
     * statement that explains it arrives — and a second copy of the rule would be a second answer.
     */
    @Bean
    public OrderFillReconciler orderFillReconciler(OrderHistoryRepository orderHistoryRepository,
                                                   CashTransactionRepository cashTransactionRepository) {
        return new OrderFillReconciler(orderHistoryRepository, cashTransactionRepository);
    }

    /**
     * Fills the earnings calendar forward on a daemon thread. One thread, so a burst of tab clicks
     * queues rather than racing Nasdaq — and the panel never waits: an unadjusted probability is
     * rendered now and the event-adjusted one appears on a later reload.
     */
    private static IntConsumer warmCalendarOnBackgroundThread(EarningsCalendarService service) {
        ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "orders-calendar-warm");
            t.setDaemon(true);
            return t;
        });
        return days -> exec.submit(() -> service.warmForward(days));
    }

    private static Consumer<Collection<String>> warmOnBackgroundThread(IntradayPriceFetchJob job) {
        ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "orders-quote-warm");
            t.setDaemon(true);
            return t;
        });
        return tickers -> exec.submit(() -> job.fetchNow(tickers));
    }

    private static Consumer<String> backfillOnBackgroundThread(PriceFetchJob job) {
        ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "orders-history-warm");
            t.setDaemon(true);
            return t;
        });
        return symbol -> exec.submit(() -> job.fetchSingleIfStale(symbol));
    }

    @Bean
    public DividendService dividendService(CashTransactionRepository cashTransactionRepository) {
        return new DividendService(cashTransactionRepository);
    }

    @Bean
    public TradeNotesRepository tradeNotesRepository(JdbcConnectionFactory connections) {
        return new TradeNotesRepository(connections);
    }

    @Bean
    public TradeNotesService tradeNotesService(CashTransactionRepository cashTransactionRepository,
                                               TradeNotesRepository tradeNotesRepository) {
        return new TradeNotesService(cashTransactionRepository, tradeNotesRepository);
    }

    @Bean
    public SyncPortfolioService syncPortfolioService(PortfolioGatherer portfolioGatherer,
                                                     SnapshotRepository snapshotRepository,
                                                     IntradayPriceRepository intradayPriceRepository,
                                                     DividendService dividendService,
                                                     YahooTickerMap yahooTickerMap,
                                                     CashTransactionRepository cashTransactionRepository,
                                                     PriceHistoryRepository priceHistoryRepository,
                                                     KeyValueStore keyValueStore) {
        return new SyncPortfolioService(portfolioGatherer, snapshotRepository, intradayPriceRepository,
                dividendService, yahooTickerMap, cashTransactionRepository, priceHistoryRepository,
                keyValueStore);
    }

    @Bean
    public PortfolioValueService portfolioValueService(CashTransactionRepository cashTransactionRepository,
                                                       PriceHistoryRepository priceHistoryRepository,
                                                       HistoricalFxRateProvider historicalFxRateProvider,
                                                       YahooTickerMap yahooTickerMap,
                                                       KeyValueStore keyValueStore) {
        return new PortfolioValueService(cashTransactionRepository, priceHistoryRepository,
                historicalFxRateProvider, yahooTickerMap, keyValueStore);
    }

    @Bean
    public PortfolioReturnService portfolioReturnService(PortfolioValueService portfolioValueService,
                                                         CashTransactionRepository cashTransactionRepository,
                                                         KeyValueStore keyValueStore,
                                                         HistoricalFxRateProvider historicalFxRateProvider) {
        return new PortfolioReturnService(portfolioValueService, cashTransactionRepository,
                keyValueStore, historicalFxRateProvider);
    }

    @Bean
    public PortfolioRiskService portfolioRiskService(PortfolioReturnService portfolioReturnService,
                                                     KeyValueStore keyValueStore) {
        return new PortfolioRiskService(portfolioReturnService, keyValueStore);
    }

    @Bean
    public DividendIncomeService dividendIncomeService(CashTransactionRepository cashTransactionRepository,
                                                       IntradayPriceRepository intradayPriceRepository,
                                                       FxRateProvider fxRateProvider,
                                                       YahooTickerMap yahooTickerMap) {
        return new DividendIncomeService(cashTransactionRepository, intradayPriceRepository,
                fxRateProvider, yahooTickerMap);
    }

    @Bean
    public PositionDetailService positionDetailService(CashTransactionRepository cashTransactionRepository,
                                                       PriceHistoryRepository priceHistoryRepository,
                                                       IntradayPriceRepository intradayPriceRepository,
                                                       FxRateProvider fxRateProvider,
                                                       YahooTickerMap yahooTickerMap) {
        return new PositionDetailService(cashTransactionRepository, priceHistoryRepository,
                intradayPriceRepository, fxRateProvider, yahooTickerMap);
    }

    @Bean
    public CorrelationService correlationService(CashTransactionRepository cashTransactionRepository,
                                                 PriceHistoryRepository priceHistoryRepository,
                                                 IntradayPriceRepository intradayPriceRepository,
                                                 FxRateProvider fxRateProvider,
                                                 YahooTickerMap yahooTickerMap) {
        return new CorrelationService(cashTransactionRepository, priceHistoryRepository,
                intradayPriceRepository, fxRateProvider, yahooTickerMap);
    }

    @Bean
    public ConcentrationService concentrationService(AllocationService allocationService,
                                                     CashTransactionRepository cashTransactionRepository,
                                                     IntradayPriceRepository intradayPriceRepository,
                                                     FxRateProvider fxRateProvider,
                                                     YahooTickerMap yahooTickerMap,
                                                     ShareClassRegistry shareClassRegistry) {
        return new ConcentrationService(allocationService, cashTransactionRepository,
                intradayPriceRepository, fxRateProvider, yahooTickerMap, shareClassRegistry);
    }

    @Bean
    public TargetAllocationService targetAllocationService(ConcentrationService concentrationService,
                                                           KeyValueStore keyValueStore) {
        return new TargetAllocationService(concentrationService, keyValueStore);
    }

    @Bean
    public DividendAuditService dividendAuditService(CashTransactionRepository cashTransactionRepository) {
        return new DividendAuditService(cashTransactionRepository);
    }

    @Bean
    public ReconciliationService reconciliationService(CashTransactionRepository cashTransactionRepository,
                                                       PriceHistoryRepository priceHistoryRepository,
                                                       IntradayPriceRepository intradayPriceRepository,
                                                       YahooTickerMap yahooTickerMap) {
        return new ReconciliationService(cashTransactionRepository, priceHistoryRepository,
                intradayPriceRepository, yahooTickerMap);
    }

    @Bean
    public HealthService healthService(JdbcConnectionFactory jdbcConnectionFactory) {
        return new HealthService(jdbcConnectionFactory);
    }

    @Bean
    public CurrencyExposureService currencyExposureService(AllocationService allocationService,
                                                           CashTransactionRepository cashTransactionRepository,
                                                           IntradayPriceRepository intradayPriceRepository,
                                                           FxRateProvider fxRateProvider,
                                                           HistoricalFxRateProvider historicalFxRateProvider,
                                                           YahooTickerMap yahooTickerMap,
                                                           ShareClassRegistry shareClassRegistry) {
        return new CurrencyExposureService(allocationService, cashTransactionRepository,
                intradayPriceRepository, fxRateProvider, historicalFxRateProvider, yahooTickerMap,
                shareClassRegistry);
    }

    @Bean
    public BenchmarkReturnService benchmarkReturnService(PortfolioValueService portfolioValueService,
                                                         PriceHistoryRepository priceHistoryRepository,
                                                         YahooTickerMap yahooTickerMap) {
        return new BenchmarkReturnService(portfolioValueService, priceHistoryRepository, yahooTickerMap);
    }

    @Bean
    public WhatIfService whatIfService(CashTransactionRepository cashTransactionRepository,
                                       PriceHistoryRepository priceHistoryRepository,
                                       HistoricalFxRateProvider historicalFxRateProvider,
                                       YahooTickerMap yahooTickerMap,
                                       KeyValueStore keyValueStore) {
        return new WhatIfService(cashTransactionRepository, priceHistoryRepository,
                historicalFxRateProvider, yahooTickerMap, keyValueStore);
    }

    @Bean
    public AllocationService allocationService(CashTransactionRepository cashTransactionRepository,
                                               PriceHistoryRepository priceHistoryRepository,
                                               HistoricalFxRateProvider historicalFxRateProvider,
                                               YahooTickerMap yahooTickerMap,
                                               KeyValueStore keyValueStore,
                                               ShareClassRegistry shareClassRegistry,
                                               IntradayPriceRepository intradayPriceRepository) {
        return new AllocationService(cashTransactionRepository, priceHistoryRepository,
                historicalFxRateProvider, yahooTickerMap, keyValueStore, shareClassRegistry,
                intradayPriceRepository);
    }

    @Bean
    public SectorClassifier sectorClassifier() {
        return new SectorClassifier();
    }

    @Bean
    public IndustryGroups industryGroups() {
        return new IndustryGroups();
    }

    @Bean
    public SectorBreakdownService sectorBreakdownService(AllocationService allocationService,
                                                        FundamentalsRepository fundamentalsRepository,
                                                        SectorClassifier sectorClassifier,
                                                        IndustryGroups industryGroups,
                                                        FundamentalsWarmer fundamentalsWarmer) {
        return new SectorBreakdownService(allocationService, fundamentalsRepository, sectorClassifier,
                industryGroups, fundamentalsWarmer);
    }

    @Bean
    public OutlookMappingRepository outlookMappingRepository(JdbcConnectionFactory connections) {
        return new OutlookMappingRepository(connections);
    }

    /** The Outlook tab's Monte Carlo — reads the same snapshot and look-through as the sector block. */
    @Bean
    public OutlookService outlookService(AllocationService allocationService,
                                         FundamentalsRepository fundamentalsRepository,
                                         SectorClassifier sectorClassifier,
                                         OutlookMappingRepository outlookMappingRepository,
                                         KeyValueStore keyValueStore,
                                         ShareClassRegistry shareClassRegistry,
                                         FundamentalsWarmer fundamentalsWarmer) {
        return new OutlookService(allocationService, fundamentalsRepository, sectorClassifier,
                outlookMappingRepository, keyValueStore, shareClassRegistry, fundamentalsWarmer);
    }

    @Bean
    public StyleClassifier styleClassifier() {
        return new StyleClassifier();
    }

    @Bean
    public StyleBreakdownService styleBreakdownService(AllocationService allocationService,
                                                       FundamentalsRepository fundamentalsRepository,
                                                       StyleClassifier styleClassifier,
                                                       FundamentalsWarmer fundamentalsWarmer,
                                                       DividendYieldService dividendYieldService,
                                                       @Qualifier("dividendWarmer")
                                                       FundamentalsWarmer dividendWarmer) {
        return new StyleBreakdownService(allocationService, fundamentalsRepository, styleClassifier,
                fundamentalsWarmer, dividendYieldService, dividendWarmer);
    }

    @Bean
    public DividendHistoryRepository dividendHistoryRepository(JdbcConnectionFactory connections) {
        return new DividendHistoryRepository(connections);
    }

    @Bean
    public DividendYieldService dividendYieldService(DividendHistoryRepository dividendHistoryRepository,
                                                     PriceHistoryRepository priceHistoryRepository,
                                                     YahooTickerMap yahooTickerMap) {
        return new DividendYieldService(dividendHistoryRepository, priceHistoryRepository,
                yahooTickerMap);
    }

    /**
     * Backfills the full price window — and therefore the dividend stream that rides with it — for
     * held symbols whose payment history has never been read end to end. Same cooldown machinery
     * as {@link #fundamentalsWarmer}, a separate instance because it calls a different fetcher and
     * must not share that one's per-symbol cooldown.
     */
    @Bean("dividendWarmer")
    public FundamentalsWarmer dividendWarmer(PriceFetchJob priceFetchJob) {
        ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "dividend-warm");
            t.setDaemon(true);
            return t;
        });
        return new FundamentalsWarmer(symbols -> exec.submit(() -> {
            for (String s : symbols) priceFetchJob.fetchSingle(s);
        }), "dividend history");
    }

    @Bean
    public AttributionService attributionService(CashTransactionRepository cashTransactionRepository,
                                                 PriceHistoryRepository priceHistoryRepository,
                                                 IntradayPriceRepository intradayPriceRepository,
                                                 HistoricalFxRateProvider historicalFxRateProvider,
                                                 FxRateProvider fxRateProvider,
                                                 YahooTickerMap yahooTickerMap) {
        return new AttributionService(cashTransactionRepository, priceHistoryRepository,
                intradayPriceRepository, historicalFxRateProvider, fxRateProvider, yahooTickerMap);
    }

    @Bean
    public ContributionService contributionService(CashTransactionRepository cashTransactionRepository,
                                                   KeyValueStore keyValueStore,
                                                   HistoricalFxRateProvider historicalFxRateProvider) {
        return new ContributionService(cashTransactionRepository, keyValueStore,
                historicalFxRateProvider);
    }

    @Bean
    public SyncFromCashService syncFromCashService(CashTransactionRepository cashTransactionRepository,
                                                   IntradayPriceRepository intradayPriceRepository,
                                                   FxRateProvider fxRateProvider,
                                                   YahooTickerMap yahooTickerMap,
                                                   PriceHistoryRepository priceHistoryRepository) {
        return new SyncFromCashService(cashTransactionRepository, intradayPriceRepository,
                fxRateProvider, yahooTickerMap, priceHistoryRepository);
    }

    @Bean
    public OrderHistoryRepository orderHistoryRepository(JdbcConnectionFactory connections) {
        return new OrderHistoryRepository(connections);
    }

    @Bean
    public OrderGroupRepository orderGroupRepository(JdbcConnectionFactory connections) {
        return new OrderGroupRepository(connections);
    }

    /**
     * The Ladders panel's use case. It takes the order-history store only to carry an intended
     * rung's note onto the order the user says it became — annotations live in one place for every
     * order, rung or not.
     */
    @Bean
    public LadderService ladderService(OrderGroupRepository orderGroupRepository,
                                       OrderHistoryRepository orderHistoryRepository) {
        return new LadderService(orderGroupRepository, orderHistoryRepository);
    }

    /**
     * The Share-class switches panel's use case — the same group store as ladders, a different
     * assembler. It additionally reads the cash ledger, because the question that actually blocks a
     * switch is whether the money has reached the buying account in the buying currency.
     */
    @Bean
    public SwitchService switchService(OrderGroupRepository orderGroupRepository,
                                       OrderHistoryRepository orderHistoryRepository,
                                       CashTransactionRepository cashTransactionRepository) {
        return new SwitchService(orderGroupRepository, orderHistoryRepository,
                cashTransactionRepository);
    }

    /**
     * Which listings are one holding, for the views that measure exposure.
     *
     * <p>Bound to the switch service by a method reference rather than by injecting it, so
     * allocation, concentration and currency depend on the question and not on the panel that
     * answers it. If a second way of declaring a share class ever appears, it is composed here.
     */
    @Bean
    public ShareClassRegistry shareClassRegistry(SwitchService switchService) {
        return switchService::shareClasses;
    }

    @Bean
    public AssetTransferService assetTransferService(CashTransactionRepository cashTransactionRepository) {
        return new AssetTransferService(cashTransactionRepository);
    }

    @Bean
    public SectorGroupKeyProvider sectorGroupKeyProvider(SectorClassifier sectorClassifier,
                                                         FundamentalsRepository fundamentalsRepository) {
        return new SectorGroupKeyProvider(sectorClassifier, fundamentalsRepository);
    }

    @Bean
    public LedgerGroupingService ledgerGroupingService(SectorGroupKeyProvider sectorGroupKeyProvider) {
        return new LedgerGroupingService(sectorGroupKeyProvider);
    }

    @Bean
    public HistoricalScenarioService historicalScenarioService(SyncFromCashService syncFromCashService,
                                                               PriceHistoryRepository priceHistoryRepository,
                                                               HistoricalFxRateProvider historicalFxRateProvider,
                                                               YahooTickerMap yahooTickerMap,
                                                               KeyValueStore keyValueStore) {
        return new HistoricalScenarioService(syncFromCashService, priceHistoryRepository,
                historicalFxRateProvider, yahooTickerMap, keyValueStore);
    }

    @Bean
    public LivePricesService livePricesService(CashTransactionRepository cashTransactionRepository,
                                               IntradayPriceRepository intradayPriceRepository,
                                               PriceHistoryRepository priceHistoryRepository,
                                               FxRateProvider fxRateProvider,
                                               YahooTickerMap yahooTickerMap,
                                               MarketHoursCache marketHoursCache,
                                               PreviousCloseCache previousCloseCache,
                                               SectorGroupKeyProvider sectorGroupKeyProvider) {
        return new LivePricesService(cashTransactionRepository, intradayPriceRepository,
                priceHistoryRepository, fxRateProvider, yahooTickerMap, marketHoursCache,
                previousCloseCache, sectorGroupKeyProvider);
    }

    /**
     * Shared between the intraday fetch job (writer) and the Live tab (reader) — a singleton so
     * the calendars the job collects on its pass are the ones the dashboard renders against.
     */
    @Bean
    public MarketHoursCache marketHoursCache() {
        return new MarketHoursCache();
    }

    /**
     * Shared the same way as the calendars, and for the same reason: the Day Δ baseline the Live
     * tab renders has to be the one the intraday pass just read off the feed.
     */
    @Bean
    public PreviousCloseCache previousCloseCache() {
        return new PreviousCloseCache();
    }

    @Bean
    public ExportExcelService exportExcelService(PortfolioGatherer portfolioGatherer,
                                                 DividendService dividendService,
                                                 ExcelReportWriter excelReportWriter,
                                                 @Value("${portfolio.output-dir:}") String outputDir) {
        Path dir = outputDir.isBlank()
                ? Path.of(System.getProperty("user.home"), "Documents")
                : Path.of(outputDir);
        return new ExportExcelService(portfolioGatherer, dividendService, excelReportWriter, dir);
    }

    @Bean
    public AjBellCashImporter ajBellCashImporter(JdbcConnectionFactory jdbcConnectionFactory,
                                                 CashTransactionRepository cashTransactionRepository,
                                                 InstrumentMappingRepository instrumentMappingRepository,
                                                 AjBellFileRouter ajBellFileRouter) {
        return new AjBellCashImporter(jdbcConnectionFactory.dbDir(), cashTransactionRepository,
                instrumentMappingRepository::loadAliases, ajBellFileRouter);
    }

    @Bean
    public RothIraCashImporter rothIraCashImporter(JdbcConnectionFactory jdbcConnectionFactory,
                                                   CashTransactionRepository cashTransactionRepository,
                                                   HistoricalFxRateProvider historicalFxRateProvider) {
        return new RothIraCashImporter(jdbcConnectionFactory.dbDir(),
                cashTransactionRepository, historicalFxRateProvider);
    }

    @Bean
    public IiCashImporter iiCashImporter(JdbcConnectionFactory jdbcConnectionFactory,
                                         CashTransactionRepository cashTransactionRepository,
                                         HistoricalFxRateProvider historicalFxRateProvider,
                                         KeyValueStore keyValueStore) {
        // Read on every import rather than captured: GiltPriceFetchJob refreshes the map hourly.
        return new IiCashImporter(jdbcConnectionFactory.dbDir(),
                cashTransactionRepository, historicalFxRateProvider,
                () -> keyValueStore.getStringMap(GiltPriceFetchJob.SEDOL_MAP_KEY));
    }

    @Bean
    public ImportCashService importCashService(@Value("${portfolio.input-dir:}") String inputDir,
                                               java.util.List<CashImporter> cashImporters,
                                               OrderFillReconciler orderFillReconciler) {
        return new ImportCashService(inputDir(inputDir), cashImporters, orderFillReconciler);
    }

    @Bean
    public InstrumentMappingRepository instrumentMappingRepository(JdbcConnectionFactory connections) {
        return new InstrumentMappingRepository(connections);
    }

    /**
     * Committed {@code yahoo-tickers.properties} plus the user's {@code ticker_mappings} overlay.
     * A method reference, not the loaded map: the singleton re-reads it on every mutation, so a
     * mapping added on the dashboard reaches all ~30 consumers without a restart.
     */
    @Bean
    public YahooTickerMap yahooTickerMap(InstrumentMappingRepository instrumentMappingRepository) {
        return new YahooTickerMap(instrumentMappingRepository::loadTickerMappings);
    }

    @Bean
    public InstrumentMappingService instrumentMappingService(InstrumentMappingRepository instrumentMappingRepository,
                                                             YahooTickerMap yahooTickerMap,
                                                             YahooPriceFetcher yahooPriceFetcher,
                                                             PriceFetchJob priceFetchJob,
                                                             CashTransactionRepository cashTransactionRepository) {
        return new InstrumentMappingService(instrumentMappingRepository, yahooTickerMap,
                yahooPriceFetcher, priceFetchJob, cashTransactionRepository);
    }

    @Bean
    public YahooPriceFetcher yahooPriceFetcher() {
        return new YahooPriceFetcher();
    }

    @Bean
    public PriceFetchJob priceFetchJob(CashTransactionRepository cashTransactionRepository,
                                       PriceHistoryRepository priceHistoryRepository,
                                       YahooPriceFetcher yahooPriceFetcher,
                                       YahooTickerMap yahooTickerMap,
                                       KeyValueStore keyValueStore,
                                       DividendHistoryRepository dividendHistoryRepository) {
        return new PriceFetchJob(cashTransactionRepository, priceHistoryRepository,
                yahooPriceFetcher, yahooTickerMap, keyValueStore, dividendHistoryRepository);
    }

    @Bean
    public IntradayPriceFetchJob intradayPriceFetchJob(CashTransactionRepository cashTransactionRepository,
                                                       IntradayPriceRepository intradayPriceRepository,
                                                       YahooPriceFetcher yahooPriceFetcher,
                                                       YahooTickerMap yahooTickerMap,
                                                       KeyValueStore keyValueStore,
                                                       MarketHoursCache marketHoursCache,
                                                       PreviousCloseCache previousCloseCache) {
        return new IntradayPriceFetchJob(cashTransactionRepository, intradayPriceRepository,
                yahooPriceFetcher, yahooTickerMap, keyValueStore, marketHoursCache,
                previousCloseCache);
    }


    /**
     * The dormancy gate. Depends on the three fetch jobs rather than the scheduler, because what
     * it needs is the work itself: after a long sleep the scheduled triggers come back on their
     * own but neither backfills the ticks it was suspended through.
     */
    @Bean
    public CatchUpService catchUpService(PriceFetchJob priceFetchJob,
                                         IntradayPriceFetchJob intradayPriceFetchJob,
                                         GiltPriceFetchJob giltPriceFetchJob) {
        return new CatchUpService(priceFetchJob, intradayPriceFetchJob, giltPriceFetchJob);
    }

    @Bean
    public GiltPriceFetcher giltPriceFetcher() {
        return new GiltPriceFetcher();
    }

    /**
     * Benchmark gilt yields for the Reference page. Its own bean, apart from the service, so a test
     * can stand a fake in front of it and never reach CNBC.
     */
    @Bean
    public GiltYieldFeed giltYieldFeed() {
        return new CnbcGiltYieldFetcher();
    }

    @Bean
    public GiltYieldService giltYieldService(GiltYieldFeed giltYieldFeed) {
        return new GiltYieldService(giltYieldFeed);
    }

    /**
     * Shares {@link CikRegistry} with the earnings proxy and the operating line — one SEC ticker
     * file on disk, resolved dynamically, so the P/E chart offers whatever the universe holds
     * rather than a hand-written list of seven names.
     */
    @Bean
    public EdgarFundamentalsFetcher edgarFundamentalsFetcher(
            JdbcConnectionFactory jdbcConnectionFactory) {
        return new EdgarFundamentalsFetcher(new CikRegistry(jdbcConnectionFactory.dbDir()));
    }

    @Bean
    public FundamentalsService fundamentalsService(EdgarFundamentalsFetcher edgarFundamentalsFetcher,
                                                   PriceHistoryRepository priceHistoryRepository,
                                                   FundamentalsRepository fundamentalsRepository,
                                                   YahooTickerMap yahooTickerMap) {
        return new FundamentalsService(edgarFundamentalsFetcher, priceHistoryRepository,
                fundamentalsRepository, yahooTickerMap);
    }

    @Bean
    public YahooQuoteSummaryFetcher yahooQuoteSummaryFetcher() {
        return new YahooQuoteSummaryFetcher();
    }

    @Bean
    public PortfolioFundamentalsService portfolioFundamentalsService(
            YahooQuoteSummaryFetcher yahooQuoteSummaryFetcher,
            YahooTickerMap yahooTickerMap,
            KeyValueStore keyValueStore,
            FundamentalsRepository fundamentalsRepository,
            OperatingLineService operatingLineService) {
        return new PortfolioFundamentalsService(yahooQuoteSummaryFetcher, yahooTickerMap,
                keyValueStore, fundamentalsRepository, operatingLineService);
    }

    @Bean
    public OperatingLineRepository operatingLineRepository(JdbcConnectionFactory connections) {
        return new OperatingLineRepository(connections);
    }

    /**
     * The operating line's own source. Shares {@link CikRegistry} with the earnings proxy — one
     * copy of SEC's ticker file serves both — and is the only reader of {@code companyconcept}.
     */
    @Bean
    public EdgarXbrlFetcher edgarXbrlFetcher(JdbcConnectionFactory jdbcConnectionFactory) {
        return new EdgarXbrlFetcher(new CikRegistry(jdbcConnectionFactory.dbDir()));
    }

    @Bean
    public OperatingLineService operatingLineService(EdgarXbrlFetcher edgarXbrlFetcher,
                                                     YahooTickerMap yahooTickerMap,
                                                     FundamentalsRepository fundamentalsRepository,
                                                     OperatingLineRepository operatingLineRepository) {
        return new OperatingLineService(edgarXbrlFetcher, yahooTickerMap, fundamentalsRepository,
                operatingLineRepository);
    }

    @Bean
    public OperatingLineFetchJob operatingLineFetchJob(OperatingLineService operatingLineService) {
        return new OperatingLineFetchJob(operatingLineService);
    }

    @Bean
    public FundamentalsFetchJob fundamentalsFetchJob(PortfolioFundamentalsService portfolioFundamentalsService) {
        return new FundamentalsFetchJob(portfolioFundamentalsService);
    }

    /**
     * Off-cycle fundamentals fetch for the sector and style blocks. One daemon thread, so a burst
     * of tab clicks queues instead of racing Yahoo, and neither panel ever waits on it — the
     * sector appears on the next load. Same idiom as the Open-orders quote warm above.
     */
    @Bean
    public FundamentalsWarmer fundamentalsWarmer(PortfolioFundamentalsService portfolioFundamentalsService) {
        ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "fundamentals-warm");
            t.setDaemon(true);
            return t;
        });
        return new FundamentalsWarmer(
                symbols -> exec.submit(() -> portfolioFundamentalsService.refreshSymbols(symbols)));
    }

    @Bean
    public GiltPriceFetchJob giltPriceFetchJob(GiltPriceFetcher giltPriceFetcher,
                                               IntradayPriceRepository intradayPriceRepository,
                                               PriceHistoryRepository priceHistoryRepository,
                                               KeyValueStore keyValueStore) {
        return new GiltPriceFetchJob(giltPriceFetcher, intradayPriceRepository,
                priceHistoryRepository, keyValueStore);
    }

    @Bean
    public ImportGiltPricesService importGiltPricesService(@Value("${portfolio.input-dir:}") String inputDir,
                                                           JdbcConnectionFactory jdbcConnectionFactory,
                                                           PriceHistoryRepository priceHistoryRepository) {
        return new ImportGiltPricesService(inputDir(inputDir), jdbcConnectionFactory.dbDir(),
                priceHistoryRepository);
    }

    // ---- Watchlist (volatility-trading monitor + alerts) --------------------

    @Bean
    public WatchlistRepository watchlistRepository(JdbcConnectionFactory connections,
                                                   KeyValueStore keyValueStore) {
        return new WatchlistRepository(connections, keyValueStore);
    }

    @Bean
    public WatchlistService watchlistService(WatchlistRepository watchlistRepository,
                                             PriceHistoryRepository priceHistoryRepository,
                                             IntradayPriceRepository intradayPriceRepository,
                                             FundamentalsRepository fundamentalsRepository,
                                             CashTransactionRepository cashTransactionRepository,
                                             FxRateProvider fxRateProvider,
                                             YahooTickerMap yahooTickerMap,
                                             UnresolvedSymbols unresolvedSymbols,
                                             KeyValueStore keyValueStore) {
        return new WatchlistService(watchlistRepository, priceHistoryRepository, intradayPriceRepository,
                fundamentalsRepository, cashTransactionRepository, fxRateProvider, yahooTickerMap,
                unresolvedSymbols, keyValueStore);
    }

    /**
     * SMTP alert channel. Disabled by default — fill in {@code portfolio.alert.mail.*} (Gmail:
     * host {@code smtp.gmail.com}, port {@code 587}, STARTTLS, username + app password) and set
     * {@code enabled=true} to turn on watchlist emails.
     */
    @Bean
    public AlertNotifier alertNotifier(
            @Value("${portfolio.alert.mail.enabled:false}") boolean enabled,
            @Value("${portfolio.alert.mail.host:smtp.gmail.com}") String host,
            @Value("${portfolio.alert.mail.port:587}") int port,
            @Value("${portfolio.alert.mail.starttls:true}") boolean startTls,
            @Value("${portfolio.alert.mail.username:}") String username,
            @Value("${portfolio.alert.mail.password:}") String password,
            @Value("${portfolio.alert.mail.from:}") String from,
            @Value("${portfolio.alert.mail.to:}") String to) {
        return new SmtpAlertNotifier(new SmtpAlertNotifier.Settings(
                enabled, host, port, startTls, username, password, from, to));
    }

    @Bean
    public WatchlistAlertJob watchlistAlertJob(WatchlistService watchlistService,
                                               AlertNotifier alertNotifier,
                                               KeyValueStore keyValueStore) {
        return new WatchlistAlertJob(watchlistService, alertNotifier, keyValueStore);
    }

    // ---- Calendar reminders -------------------------------------------------

    @Bean
    public ReminderRepository reminderRepository(JdbcConnectionFactory connections) {
        return new ReminderRepository(connections);
    }

    /**
     * Depends on {@link EarningsCalendarService} for the "when does this next report" lookup rather
     * than reaching for the feeds itself — that service already owns the precedence between the
     * market calendar and the fundamentals snapshot, and a second copy of it would be a second
     * answer to the same question.
     */
    @Bean
    public ReminderService reminderService(ReminderRepository reminderRepository,
                                           EarningsCalendarService earningsCalendarService,
                                           KeyValueStore keyValueStore,
                                           AlertNotifier alertNotifier) {
        return new ReminderService(reminderRepository, earningsCalendarService, keyValueStore,
                alertNotifier);
    }

    @Bean
    public ReminderJob reminderJob(ReminderService reminderService,
                                   AlertNotifier alertNotifier,
                                   KeyValueStore keyValueStore) {
        return new ReminderJob(reminderService, alertNotifier, keyValueStore);
    }

    // ---- What a print meant (the Just reported detail) ----------------------

    @Bean
    public NasdaqCompanyEarningsFetcher nasdaqCompanyEarningsFetcher() {
        return new NasdaqCompanyEarningsFetcher();
    }

    @Bean
    public EarningsPrintRepository earningsPrintRepository(JdbcConnectionFactory connections) {
        return new EarningsPrintRepository(connections);
    }

    /**
     * Reads the reminder universe through {@link ReminderService} rather than rebuilding it: the
     * three KV sets behind it already answer "held, watched or under an order", and a second copy
     * would be a second thing to keep in step. Nothing flows the other way — the reminders payload
     * knows nothing about this, which is what keeps the mail job's cost unchanged.
     */
    @Bean
    public EarningsPrintService earningsPrintService(ReminderService reminderService,
                                                     EarningsCalendarService earningsCalendarService,
                                                     EarningsPrintRepository earningsPrintRepository,
                                                     PriceHistoryRepository priceHistoryRepository,
                                                     YahooTickerMap yahooTickerMap,
                                                     YahooQuoteSummaryFetcher yahooQuoteSummaryFetcher,
                                                     NasdaqCompanyEarningsFetcher nasdaqCompanyEarningsFetcher,
                                                     AllocationService allocationService,
                                                     OrderHistoryRepository orderHistoryRepository) {
        return new EarningsPrintService(reminderService, earningsCalendarService,
                earningsPrintRepository, priceHistoryRepository, yahooTickerMap,
                yahooQuoteSummaryFetcher, nasdaqCompanyEarningsFetcher, allocationService,
                orderHistoryRepository);
    }

    @Bean
    public EarningsPrintFetchJob earningsPrintFetchJob(EarningsPrintService earningsPrintService) {
        return new EarningsPrintFetchJob(earningsPrintService);
    }

    // ---- Swing-strategy validation statistics -------------------------------

    @Bean
    public EarningsDateRepository earningsDateRepository(JdbcConnectionFactory connections) {
        return new EarningsDateRepository(connections);
    }

    @Bean
    public EarningsCalendarProvider earningsCalendarProvider(JdbcConnectionFactory jdbcConnectionFactory) {
        return new EdgarEarningsFetcher(new CikRegistry(jdbcConnectionFactory.dbDir()));
    }

    @Bean
    public EarningsService earningsService(EarningsCalendarProvider earningsCalendarProvider,
                                           EarningsDateRepository earningsDateRepository,
                                           KeyValueStore keyValueStore) {
        return new EarningsService(earningsCalendarProvider, earningsDateRepository, keyValueStore);
    }

    // ---- Earnings calendar (Nasdaq feed) ------------------------------------

    @Bean
    public EarningsCalendarFeed earningsCalendarFeed() {
        return new NasdaqEarningsFetcher();
    }

    @Bean
    public EarningsCalendarRepository earningsCalendarRepository(JdbcConnectionFactory connections) {
        return new EarningsCalendarRepository(connections);
    }

    @Bean
    public EarningsCalendarService earningsCalendarService(EarningsCalendarFeed earningsCalendarFeed,
                                                           EarningsCalendarRepository earningsCalendarRepository,
                                                           KeyValueStore keyValueStore,
                                                           AllocationService allocationService,
                                                           FundamentalsRepository fundamentalsRepository,
                                                           YahooTickerMap yahooTickerMap) {
        return new EarningsCalendarService(earningsCalendarFeed, earningsCalendarRepository,
                keyValueStore, allocationService, fundamentalsRepository, yahooTickerMap);
    }

    @Bean
    public SwingAnalysisService swingAnalysisService(PriceHistoryRepository priceHistoryRepository,
                                                     YahooTickerMap yahooTickerMap,
                                                     KeyValueStore keyValueStore,
                                                     PriceFetchJob priceFetchJob,
                                                     EarningsService earningsService) {
        return new SwingAnalysisService(priceHistoryRepository, yahooTickerMap,
                keyValueStore, priceFetchJob, earningsService);
    }

    // ---- Trend-filter backtest ----------------------------------------------

    @Bean
    public TrendAnalysisService trendAnalysisService(PriceHistoryRepository priceHistoryRepository,
                                                     YahooTickerMap yahooTickerMap,
                                                     KeyValueStore keyValueStore,
                                                     PriceFetchJob priceFetchJob) {
        return new TrendAnalysisService(priceHistoryRepository, yahooTickerMap,
                keyValueStore, priceFetchJob);
    }

    // ---- Momentum rotation backtest -----------------------------------------

    @Bean
    public MomentumAnalysisService momentumAnalysisService(PriceHistoryRepository priceHistoryRepository,
                                                           YahooTickerMap yahooTickerMap,
                                                           KeyValueStore keyValueStore,
                                                           PriceFetchJob priceFetchJob) {
        return new MomentumAnalysisService(priceHistoryRepository, yahooTickerMap,
                keyValueStore, priceFetchJob);
    }

    @Bean
    public MomentumSignalsService momentumSignalsService(PriceHistoryRepository priceHistoryRepository,
                                                         YahooTickerMap yahooTickerMap,
                                                         KeyValueStore keyValueStore,
                                                         PriceFetchJob priceFetchJob) {
        return new MomentumSignalsService(priceHistoryRepository, yahooTickerMap,
                keyValueStore, priceFetchJob);
    }

    @Bean
    public RangeAnalysisService rangeAnalysisService(PriceHistoryRepository priceHistoryRepository,
                                                     YahooTickerMap yahooTickerMap,
                                                     HistoricalFxRateProvider historicalFxRateProvider,
                                                     KeyValueStore keyValueStore,
                                                     PriceFetchJob priceFetchJob) {
        return new RangeAnalysisService(priceHistoryRepository, yahooTickerMap,
                historicalFxRateProvider, keyValueStore, priceFetchJob);
    }
}
