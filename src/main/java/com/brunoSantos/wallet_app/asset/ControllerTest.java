package com.brunoSantos.wallet_app.asset;

import com.brunoSantos.wallet_app.asset.domain.Asset;
import com.brunoSantos.wallet_app.asset.service.AssetPriceService;
import com.brunoSantos.wallet_app.shared.config.OpenApiConfiguration.ApiErrors;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.brunoSantos.wallet_app.shared.config.OpenApiConfiguration.NON_BLANK;

@RestController
@RequestMapping("/teste")
@RequiredArgsConstructor
public class ControllerTest {
    private final AssetPriceService assetPriceService;

    @PostMapping("/assets/{ticker}/update-price")
    @ApiErrors({400, 404, 502, 503, 504})
    public ResponseEntity<Asset> updatePrice(
            @Parameter(schema = @Schema(minLength = 1, pattern = NON_BLANK)) @PathVariable @NotBlank String ticker) {

        var teste = assetPriceService.updatePrice(ticker);

        return ResponseEntity.ok(teste);
    }

}
