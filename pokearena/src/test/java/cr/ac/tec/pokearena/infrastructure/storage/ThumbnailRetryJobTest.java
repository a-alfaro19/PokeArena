package cr.ac.tec.pokearena.infrastructure.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import cr.ac.tec.pokearena.application.usecase.ThumbnailRetryUseCase;

/**
 * Propósito: probar que la tarea de reintentos de miniaturas sobrevive a una falla (sección 7.1; ADR-002).
 * Responsabilidades: comprobar que una excepción de la ejecución se registra en ERROR con su traza, no
 * escapa al planificador y la ejecución siguiente vuelve a intentarlo.
 * Referencia: sección 7.1 y Fase 1 del Sprint 4 (tareas en segundo plano).
 */
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Tarea de reintentos de miniaturas ante una falla")
class ThumbnailRetryJobTest {

    @Test
    @DisplayName("Una falla se registra con su traza y la siguiente ejecución vuelve a intentarlo")
    void survivesFailure(CapturedOutput output) {
        ThumbnailRetryUseCase retries = mock(ThumbnailRetryUseCase.class);
        when(retries.execute()).thenThrow(new IllegalStateException("disco no disponible")).thenReturn(List.of());
        ThumbnailRetryJob job = new ThumbnailRetryJob(retries);

        assertThatCode(job::run).doesNotThrowAnyException();
        assertThatCode(job::run).doesNotThrowAnyException();

        verify(retries, times(2)).execute();
        assertThat(output).contains("ERROR").contains("Falló la ejecución de los reintentos de miniaturas")
                .contains("java.lang.IllegalStateException: disco no disponible");
    }
}
