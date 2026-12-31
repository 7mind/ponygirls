import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RunInfo, RunInfo_JsonCodec, RunInfo_UEBACodec} from './RunInfo.js'

export class RunResult implements BaboonGeneratedLatest {
    private readonly _run: RunInfo;

    constructor(run: RunInfo) {
        this._run = run
    }

    public get run(): RunInfo {
        return this._run;
    }

    public toJSON(): Record<string, unknown> {
        return {
            run: this._run
        };
    }

    public with(overrides: {run?: RunInfo}): RunResult {
        return new RunResult(
            'run' in overrides ? overrides.run! : this._run
        );
    }

    public static fromPlain(obj: {run: RunInfo}): RunResult {
        return new RunResult(
            obj.run
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RunResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RunResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RunResult'
    public baboonTypeIdentifier() {
        return RunResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return RunResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return RunResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return RunResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): RunResult_JsonCodec {
        return RunResult_JsonCodec.instance
    }
    public static binCodec(): RunResult_UEBACodec {
        return RunResult_UEBACodec.instance
    }
}

export class RunResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RunResult): unknown {
        if (this !== RunResult_JsonCodec.lazyInstance.value) {
          return RunResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "run": RunInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.run),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RunResult {
        if (this !== RunResult_JsonCodec .lazyInstance.value) {
            return RunResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RunResult (
            RunInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["run"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RunResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RunResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RunResult'
    public baboonTypeIdentifier() {
        return RunResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RunResult_JsonCodec())
    public static get instance(): RunResult_JsonCodec {
        return RunResult_JsonCodec.lazyInstance.value
    }
}

export class RunResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RunResult, writer: BaboonBinWriter): void {
        if (this !== RunResult_UEBACodec.lazyInstance.value) {
            RunResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                RunInfo_UEBACodec.instance.encode(ctx, value.run, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            RunInfo_UEBACodec.instance.encode(ctx, value.run, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RunResult {
        if (this !== RunResult_UEBACodec .lazyInstance.value) {
            return RunResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const run = RunInfo_UEBACodec.instance.decode(ctx, reader);
        return new RunResult(
            run,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RunResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RunResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RunResult'
    public baboonTypeIdentifier() {
        return RunResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RunResult_UEBACodec())
    public static get instance(): RunResult_UEBACodec {
        return RunResult_UEBACodec.lazyInstance.value
    }
}