import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {IndexingSettings, IndexingSettings_JsonCodec, IndexingSettings_UEBACodec} from './IndexingSettings.js'
import {ModelRateBasis, ModelRateBasis_JsonCodec, ModelRateBasis_UEBACodec} from './ModelRateBasis.js'
import {ModelUsageSlice, ModelUsageSlice_JsonCodec, ModelUsageSlice_UEBACodec} from './ModelUsageSlice.js'

export class ModelUsageResult implements BaboonGeneratedLatest {
    private readonly _observedAt: string;
    private readonly _processStartedAt: string;
    private readonly _windowStartAt: string;
    private readonly _windowEndAt: string;
    private readonly _coveredMillis: number;
    private readonly _basis: ModelRateBasis;
    private readonly _settings: IndexingSettings;
    private readonly _samples: Array<ModelUsageSlice>;

    constructor(observedAt: string, processStartedAt: string, windowStartAt: string, windowEndAt: string, coveredMillis: number, basis: ModelRateBasis, settings: IndexingSettings, samples: Array<ModelUsageSlice>) {
        this._observedAt = observedAt
        this._processStartedAt = processStartedAt
        this._windowStartAt = windowStartAt
        this._windowEndAt = windowEndAt
        this._coveredMillis = coveredMillis
        this._basis = basis
        this._settings = settings
        this._samples = samples
    }

    public get observedAt(): string {
        return this._observedAt;
    }
    public get processStartedAt(): string {
        return this._processStartedAt;
    }
    public get windowStartAt(): string {
        return this._windowStartAt;
    }
    public get windowEndAt(): string {
        return this._windowEndAt;
    }
    public get coveredMillis(): number {
        return this._coveredMillis;
    }
    public get basis(): ModelRateBasis {
        return this._basis;
    }
    public get settings(): IndexingSettings {
        return this._settings;
    }
    public get samples(): Array<ModelUsageSlice> {
        return this._samples;
    }

    public toJSON(): Record<string, unknown> {
        return {
            observedAt: this._observedAt,
            processStartedAt: this._processStartedAt,
            windowStartAt: this._windowStartAt,
            windowEndAt: this._windowEndAt,
            coveredMillis: this._coveredMillis,
            basis: this._basis,
            settings: this._settings,
            samples: this._samples
        };
    }

    public with(overrides: {observedAt?: string; processStartedAt?: string; windowStartAt?: string; windowEndAt?: string; coveredMillis?: number; basis?: ModelRateBasis; settings?: IndexingSettings; samples?: Array<ModelUsageSlice>}): ModelUsageResult {
        return new ModelUsageResult(
            'observedAt' in overrides ? overrides.observedAt! : this._observedAt,
            'processStartedAt' in overrides ? overrides.processStartedAt! : this._processStartedAt,
            'windowStartAt' in overrides ? overrides.windowStartAt! : this._windowStartAt,
            'windowEndAt' in overrides ? overrides.windowEndAt! : this._windowEndAt,
            'coveredMillis' in overrides ? overrides.coveredMillis! : this._coveredMillis,
            'basis' in overrides ? overrides.basis! : this._basis,
            'settings' in overrides ? overrides.settings! : this._settings,
            'samples' in overrides ? overrides.samples! : this._samples
        );
    }

    public static fromPlain(obj: {observedAt: string; processStartedAt: string; windowStartAt: string; windowEndAt: string; coveredMillis: number; basis: ModelRateBasis; settings: IndexingSettings; samples: Array<ModelUsageSlice>}): ModelUsageResult {
        return new ModelUsageResult(
            obj.observedAt,
            obj.processStartedAt,
            obj.windowStartAt,
            obj.windowEndAt,
            obj.coveredMillis,
            obj.basis,
            obj.settings,
            obj.samples
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ModelUsageResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ModelUsageResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ModelUsageResult'
    public baboonTypeIdentifier() {
        return ModelUsageResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ModelUsageResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ModelUsageResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ModelUsageResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ModelUsageResult_JsonCodec {
        return ModelUsageResult_JsonCodec.instance
    }
    public static binCodec(): ModelUsageResult_UEBACodec {
        return ModelUsageResult_UEBACodec.instance
    }
}

export class ModelUsageResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ModelUsageResult): unknown {
        if (this !== ModelUsageResult_JsonCodec.lazyInstance.value) {
          return ModelUsageResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "observedAt": value.observedAt,
            "processStartedAt": value.processStartedAt,
            "windowStartAt": value.windowStartAt,
            "windowEndAt": value.windowEndAt,
            "coveredMillis": value.coveredMillis,
            "basis": ModelRateBasis_JsonCodec.instance.encode(BaboonCodecContext.Default, value.basis),
            "settings": IndexingSettings_JsonCodec.instance.encode(BaboonCodecContext.Default, value.settings),
            "samples": Array.from(value.samples).map(item => ModelUsageSlice_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ModelUsageResult {
        if (this !== ModelUsageResult_JsonCodec .lazyInstance.value) {
            return ModelUsageResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ModelUsageResult (
            obj["observedAt"] as string,
            obj["processStartedAt"] as string,
            obj["windowStartAt"] as string,
            obj["windowEndAt"] as string,
            BaboonJsonDecode.i32(obj["coveredMillis"]),
            ModelRateBasis_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["basis"]),
            IndexingSettings_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["settings"]),
            (obj["samples"] as unknown[]).map(item => ModelUsageSlice_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ModelUsageResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ModelUsageResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ModelUsageResult'
    public baboonTypeIdentifier() {
        return ModelUsageResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ModelUsageResult_JsonCodec())
    public static get instance(): ModelUsageResult_JsonCodec {
        return ModelUsageResult_JsonCodec.lazyInstance.value
    }
}

export class ModelUsageResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ModelUsageResult, writer: BaboonBinWriter): void {
        if (this !== ModelUsageResult_UEBACodec.lazyInstance.value) {
            ModelUsageResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.observedAt);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.processStartedAt);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.windowStartAt);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.windowEndAt);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.coveredMillis);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                ModelRateBasis_UEBACodec.instance.encode(ctx, value.basis, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                IndexingSettings_UEBACodec.instance.encode(ctx, value.settings, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 13)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.samples).length);
            for (const item of value.samples) {
                ModelUsageSlice_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.observedAt);
            BinTools.writeString(writer, value.processStartedAt);
            BinTools.writeString(writer, value.windowStartAt);
            BinTools.writeString(writer, value.windowEndAt);
            BinTools.writeI32(writer, value.coveredMillis);
            ModelRateBasis_UEBACodec.instance.encode(ctx, value.basis, writer);
            IndexingSettings_UEBACodec.instance.encode(ctx, value.settings, writer);
            BinTools.writeI32(writer, Array.from(value.samples).length);
            for (const item of value.samples) {
                ModelUsageSlice_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ModelUsageResult {
        if (this !== ModelUsageResult_UEBACodec .lazyInstance.value) {
            return ModelUsageResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const observedAt = BinTools.readString(reader);
        const processStartedAt = BinTools.readString(reader);
        const windowStartAt = BinTools.readString(reader);
        const windowEndAt = BinTools.readString(reader);
        const coveredMillis = BinTools.readI32(reader);
        const basis = ModelRateBasis_UEBACodec.instance.decode(ctx, reader);
        const settings = IndexingSettings_UEBACodec.instance.decode(ctx, reader);
        const samples = Array.from({ length: BinTools.readCount(reader) }, () => ModelUsageSlice_UEBACodec.instance.decode(ctx, reader));
        return new ModelUsageResult(
            observedAt,
            processStartedAt,
            windowStartAt,
            windowEndAt,
            coveredMillis,
            basis,
            settings,
            samples,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ModelUsageResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ModelUsageResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ModelUsageResult'
    public baboonTypeIdentifier() {
        return ModelUsageResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ModelUsageResult_UEBACodec())
    public static get instance(): ModelUsageResult_UEBACodec {
        return ModelUsageResult_UEBACodec.lazyInstance.value
    }
}