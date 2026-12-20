package com.brunoSantos.wallet_app.wallet.controller;

import com.brunoSantos.wallet_app.wallet.dto.CreateWalletRequest;
import com.brunoSantos.wallet_app.wallet.dto.UpdateWalletRequest;
import com.brunoSantos.wallet_app.wallet.dto.WalletBasicInfoResponse;
import com.brunoSantos.wallet_app.wallet.dto.WalletPriceRefreshResponse;
import com.brunoSantos.wallet_app.wallet.dto.WalletResponse;
import com.brunoSantos.wallet_app.wallet.refresh.WalletPriceRefreshService;
import com.brunoSantos.wallet_app.wallet.service.WalletService;
import com.brunoSantos.wallet_app.wallet.exception.WalletNotFoundException;
import com.brunoSantos.wallet_app.asset.dto.AssetPriceSchedulerResponse;
import com.brunoSantos.wallet_app.asset.service.AssetPriceScheduler;
import com.brunoSantos.wallet_app.asset.service.AssetPriceSchedulerAction;
import com.brunoSantos.wallet_app.shared.dto.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.stream.Collectors;


@RestController
@RequestMapping("/wallet")
@RequiredArgsConstructor
@Tag(name = "Carteiras", description = "Gerenciamento e consulta de carteiras")
public class WalletController {

    private final WalletService walletService;
    private final WalletPriceRefreshService priceRefreshService;
    private final AssetPriceScheduler assetPriceScheduler;

    @GetMapping("/scheduler/asset-price")
    @Operation(summary = "Consultar atualização automática global desta instância")
    public ResponseEntity<AssetPriceSchedulerResponse> getAssetPriceScheduler() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new AssetPriceSchedulerResponse(assetPriceScheduler.isEnabled()));
    }

    @PostMapping("/scheduler/asset-price/{acao}")
    @Operation(summary = "Controlar atualização automática", description = "Ativa ou desativa a atualização periódica de preços. A sincronização manual continua disponível independentemente desta configuração.")
    public ResponseEntity<String> setAssetPriceScheduler(@PathVariable("acao") AssetPriceSchedulerAction action) {
        return switch (action) {
            case ATIVAR -> {
                assetPriceScheduler.start();
                yield ResponseEntity.ok("Atualização automática de preços ativada");
            }
            case DESATIVAR -> {
                boolean disabled = assetPriceScheduler.disable();
                String message = disabled
                        ? "Atualização automática de preços desativada"
                        : "A atualização automática de preços já estava desativada";
                yield ResponseEntity.ok(message);
            }
        };
    }

    @PostMapping
    @Operation(summary = "Criar carteira")
    public ResponseEntity<WalletResponse> create(@RequestBody @Valid CreateWalletRequest request) {

        var wallet = walletService.createWallet(request.name());

        return ResponseEntity.ok(
                WalletResponse.fromEntity(wallet)
        );
    }

    @GetMapping("/{id}")
    @Operation(summary = "Buscar carteira por identificador")
    public WalletResponse findById(@PathVariable Long id) {
        try {
            return WalletResponse.fromEntity(walletService.findById(id));
        } catch (WalletNotFoundException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Carteira não encontrada", ex);
        }
    }

    @GetMapping
    @Operation(summary = "Listar carteiras")
    public List<WalletResponse> findAll() {
        return walletService.findAll()
                .stream()
                .map(WalletResponse::fromEntity)
                .collect(Collectors.toList());
    }

    @GetMapping("/all/details")
    @Operation(summary = "Listar todas as carteiras")
    public List<WalletResponse> findAllWallets() {
        return walletService.findAll()
                .stream()
                .map(WalletResponse::fromEntity)
                .toList();
    }

    @GetMapping("/all")
    public List<String> findAllNames() {
        return walletService.findAll().stream()
                .map(wallet -> wallet.getName())
                .toList();
    }

    @GetMapping("/infoBasica/{walletId}")
    @Operation(summary = "Consultar resumo da carteira")
    public WalletBasicInfoResponse infoBasica(@PathVariable Long walletId) {
        return walletService.infoBasica(walletId);
    }

    @PostMapping("/{id}/price-refresh")
    @Operation(summary = "Sincronizar preços da carteira", description = "Independe do agendador. Retorna resumo e tickers com falha, inclusive em falha total (502 ou 504).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Sucesso ou nenhum ticker elegível (failedTickers vazio), ou sucesso parcial (failedTickers não vazio).",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = WalletPriceRefreshResponse.class))),
            @ApiResponse(responseCode = "404", description = "Carteira não encontrada.",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "502", description = "Todos os tickers elegíveis falharam, pelo menos um por motivo diferente de timeout. Retorna o resumo vigente e os tickers com falha.",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = WalletPriceRefreshResponse.class))),
            @ApiResponse(responseCode = "504", description = "Todas as consultas de tickers elegíveis excederam o tempo limite. Retorna o resumo vigente e os tickers com falha.",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = WalletPriceRefreshResponse.class)))
    })
    public ResponseEntity<WalletPriceRefreshResponse> refreshPrices(@PathVariable Long id) {
        try {
            var result = priceRefreshService.refreshPrices(id);
            HttpStatus status = switch (result.status()) {
                case AVAILABLE -> HttpStatus.OK;
                case PROVIDER_FAILURE -> HttpStatus.BAD_GATEWAY;
                case TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
            };
            return ResponseEntity.status(status).body(result.response());
        } catch (WalletNotFoundException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Carteira não encontrada", ex);
        }
    }

    @Deprecated
    @GetMapping("/infoBasica/{walletId}/atualizar")
    @Operation(deprecated = true, summary = "Sincronizar ativos da carteira e consultar resumo", description = "Use POST /wallet/{id}/price-refresh. Este GET legado escreve cotações e retorna somente o resumo.")
    public WalletBasicInfoResponse atualizarInfoBasica(@PathVariable Long walletId) {
        return priceRefreshService.atualizarInfoBasica(walletId);
    }

    @PutMapping
    @Operation(summary = "Renomear carteira")
    public WalletResponse renameWallet(@RequestBody UpdateWalletRequest updateWalletRequest) {
        return WalletResponse.fromEntity(walletService.update(updateWalletRequest));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Excluir carteira")
    public void delete(@PathVariable Long id) {
        walletService.delete(id);
    }

}
