package ly.count.android.sdk.ai;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Token counts of one model call, as the model reported them. A count left unset was not reported and is not sent: without an
 * output count only the input is priced, without an input count the call has no cost.
 * <p>
 * The input count includes every input token, cache reads and cache writes too, and the output count includes every output
 * token, reasoning too. The other counts are parts of those two.
 */
public class AiUsage {
    private Integer input;
    private Integer output;
    private Integer cacheRead;
    private Integer cacheWrite;
    private Integer reasoning;
    private Integer inputAudio;
    private Integer inputImage;
    private Integer outputAudio;
    private Integer outputImage;

    /**
     * Sets the count of every input token, cache reads and writes included.
     *
     * @param input token count, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiUsage setInput(@Nullable Integer input) {
        this.input = input;
        return this;
    }

    /**
     * Sets the count of every output token, reasoning included.
     *
     * @param output token count, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiUsage setOutput(@Nullable Integer output) {
        this.output = output;
        return this;
    }

    /**
     * Sets how many input tokens were read from the model's cache.
     *
     * @param cacheRead token count, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiUsage setCacheRead(@Nullable Integer cacheRead) {
        this.cacheRead = cacheRead;
        return this;
    }

    /**
     * Sets how many input tokens were written to the model's cache.
     *
     * @param cacheWrite token count, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiUsage setCacheWrite(@Nullable Integer cacheWrite) {
        this.cacheWrite = cacheWrite;
        return this;
    }

    /**
     * Sets how many output tokens the model spent on reasoning.
     *
     * @param reasoning token count, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiUsage setReasoning(@Nullable Integer reasoning) {
        this.reasoning = reasoning;
        return this;
    }

    /**
     * Sets how many input tokens were audio.
     *
     * @param inputAudio token count, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiUsage setInputAudio(@Nullable Integer inputAudio) {
        this.inputAudio = inputAudio;
        return this;
    }

    /**
     * Sets how many input tokens were images.
     *
     * @param inputImage token count, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiUsage setInputImage(@Nullable Integer inputImage) {
        this.inputImage = inputImage;
        return this;
    }

    /**
     * Sets how many output tokens were audio.
     *
     * @param outputAudio token count, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiUsage setOutputAudio(@Nullable Integer outputAudio) {
        this.outputAudio = outputAudio;
        return this;
    }

    /**
     * Sets how many output tokens were images.
     *
     * @param outputImage token count, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiUsage setOutputImage(@Nullable Integer outputImage) {
        this.outputImage = outputImage;
        return this;
    }

    /**
     * @return the input, or null when it was not set
     */
    public @Nullable Integer getInput() {
        return input;
    }

    /**
     * @return the output, or null when it was not set
     */
    public @Nullable Integer getOutput() {
        return output;
    }

    /**
     * @return the cache read, or null when it was not set
     */
    public @Nullable Integer getCacheRead() {
        return cacheRead;
    }

    /**
     * @return the cache write, or null when it was not set
     */
    public @Nullable Integer getCacheWrite() {
        return cacheWrite;
    }

    /**
     * @return the reasoning, or null when it was not set
     */
    public @Nullable Integer getReasoning() {
        return reasoning;
    }

    /**
     * @return the input audio, or null when it was not set
     */
    public @Nullable Integer getInputAudio() {
        return inputAudio;
    }

    /**
     * @return the input image, or null when it was not set
     */
    public @Nullable Integer getInputImage() {
        return inputImage;
    }

    /**
     * @return the output audio, or null when it was not set
     */
    public @Nullable Integer getOutputAudio() {
        return outputAudio;
    }

    /**
     * @return the output image, or null when it was not set
     */
    public @Nullable Integer getOutputImage() {
        return outputImage;
    }
}
