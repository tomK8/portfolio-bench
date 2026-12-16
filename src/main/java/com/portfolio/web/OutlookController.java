package com.portfolio.web;

import com.portfolio.application.OutlookService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.time.LocalDate;
import java.util.Map;

/**
 * The Outlook tab (Risk group): a Monte Carlo of the book over the next N years, with one what-if
 * move evaluated on the same scenarios, plus the per-holding class mapping it runs on.
 * {@link OutlookService} owns everything; this only binds parameters.
 */
@Controller
public class OutlookController {

    private final OutlookService outlookService;

    public OutlookController(OutlookService outlookService) {
        this.outlookService = outlookService;
    }

    /** One run. Every parameter is optional; rates are in percent. */
    @GetMapping("/outlook")
    @ResponseBody
    public OutlookService.OutlookReport outlook(
            @RequestParam(name = "set", required = false) String set,
            @RequestParam(name = "horizon", required = false) Double horizon,
            @RequestParam(name = "cashRate", required = false) Double cashRate,
            @RequestParam(name = "inflation", required = false) Double inflation,
            @RequestParam(name = "hurdle", required = false) Double hurdle,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to,
            @RequestParam(name = "amount", required = false) Double amount,
            @RequestParam(name = "bondYield", required = false) Double bondYield,
            @RequestParam(name = "bondMaturity", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate bondMaturity) {
        return outlookService.report(new OutlookService.RunRequest(set, horizon, cashRate, inflation, hurdle,
                from, to, amount, bondYield, bondMaturity));
    }

    /** Body: {@code {"symbol": "MCTS", "shares": {"EMERGING_MARKETS": 100}}} — percent per class. */
    @PostMapping("/outlook/mapping")
    @ResponseBody
    public ResponseEntity<Void> saveMapping(@RequestBody MappingEdit edit) {
        outlookService.saveMapping(edit.symbol(), edit.shares());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/outlook/mapping")
    @ResponseBody
    public ResponseEntity<Void> resetMapping(@RequestParam("symbol") String symbol) {
        outlookService.resetMapping(symbol);
        return ResponseEntity.noContent().build();
    }

    public record MappingEdit(String symbol, Map<String, Double> shares) {
    }
}
