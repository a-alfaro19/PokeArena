package cr.ac.tec.pokearena.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import cr.ac.tec.pokearena.application.usecase.RunMatchmakingUseCase;

/**
 * Propósito: probar que la tarea del emparejador sobrevive a una falla (A.10).
 * Responsabilidades: comprobar que una excepción del ciclo se registra en ERROR con su traza, no escapa al
 * planificador y el ciclo siguiente vuelve a ejecutarse.
 * Referencia: Anexo A.10 y Fase 1 del Sprint 4 (tareas en segundo plano).
 */
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Tarea del emparejador ante una falla")
class MatchmakingJobTest {

    @Test
    @DisplayName("Una falla del ciclo se registra con su traza y el siguiente ciclo se ejecuta igual")
    void survivesFailure(CapturedOutput output) {
        RunMatchmakingUseCase matchmaking = mock(RunMatchmakingUseCase.class);
        doThrow(new IllegalStateException("base caída")).doNothing().when(matchmaking).execute();
        MatchmakingJob job = new MatchmakingJob(matchmaking);

        assertThatCode(job::run).doesNotThrowAnyException();
        assertThatCode(job::run).doesNotThrowAnyException();

        verify(matchmaking, times(2)).execute();
        assertThat(output).contains("ERROR").contains("Falló el ciclo de emparejamiento")
                .contains("java.lang.IllegalStateException: base caída");
    }
}
