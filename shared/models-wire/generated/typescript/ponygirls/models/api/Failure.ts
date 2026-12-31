import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {ManagementFailure, ManagementFailure_JsonCodec, ManagementFailure_UEBACodec} from './ManagementFailure.js'
import {Span, Span_JsonCodec, Span_UEBACodec} from './Span.js'

export type Failure = Failure_Chronicle | Failure_Blabber | Failure_Haystack | Failure_Manure

export const Failure = {
    BaboonDomainVersion: '1.0.0',
    BaboonDomainIdentifier: 'ponygirls.models.api',
    BaboonTypeIdentifier: 'ponygirls.models.api/:#Failure',
    BaboonSameInVersions: ["1.0.0"],
    BaboonForwardReadable: { "1.0.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'ponygirls.models.api/:#Failure',
    jsonCodec(): Failure_JsonCodec {
        return Failure_JsonCodec.instance
    },
    binCodec(): Failure_UEBACodec {
        return Failure_UEBACodec.instance
    }
} as const

export class Failure_Chronicle implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Chronicle' as const;
    private readonly _code: string;
    private readonly _message: string;

    constructor(code: string, message: string) {
        this._code = code
        this._message = message
    }

    public get code(): string {
        return this._code;
    }
    public get message(): string {
        return this._message;
    }

    public toJSON(): Record<string, unknown> {
        return {
            code: this._code,
            message: this._message
        };
    }

    public with(overrides: {code?: string; message?: string}): Failure_Chronicle {
        return new Failure_Chronicle(
            'code' in overrides ? overrides.code! : this._code,
            'message' in overrides ? overrides.message! : this._message
        );
    }

    public static fromPlain(obj: {code: string; message: string}): Failure_Chronicle {
        return new Failure_Chronicle(
            obj.code,
            obj.message
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_Chronicle.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_Chronicle.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Chronicle'
    public baboonTypeIdentifier() {
        return Failure_Chronicle.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Failure_Chronicle.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Failure_Chronicle.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Failure_Chronicle.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_Chronicle.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Failure_Chronicle_JsonCodec {
        return Failure_Chronicle_JsonCodec.instance
    }
    public static binCodec(): Failure_Chronicle_UEBACodec {
        return Failure_Chronicle_UEBACodec.instance
    }
}

export class Failure_Chronicle_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Failure_Chronicle): unknown {
        if (this !== Failure_Chronicle_JsonCodec.lazyInstance.value) {
          return Failure_Chronicle_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "code": value.code,
            "message": value.message,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Failure_Chronicle {
        if (this !== Failure_Chronicle_JsonCodec .lazyInstance.value) {
            return Failure_Chronicle_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Failure_Chronicle (
            obj["code"] as string,
            obj["message"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_Chronicle_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_Chronicle_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Chronicle'
    public baboonTypeIdentifier() {
        return Failure_Chronicle_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_Chronicle_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_Chronicle_JsonCodec())
    public static get instance(): Failure_Chronicle_JsonCodec {
        return Failure_Chronicle_JsonCodec.lazyInstance.value
    }
}

export class Failure_Chronicle_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Failure_Chronicle, writer: BaboonBinWriter): void {
        if (this !== Failure_Chronicle_UEBACodec.lazyInstance.value) {
            Failure_Chronicle_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.code);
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
                BinTools.writeString(buffer, value.message);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.code);
            BinTools.writeString(writer, value.message);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Failure_Chronicle {
        if (this !== Failure_Chronicle_UEBACodec .lazyInstance.value) {
            return Failure_Chronicle_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const code = BinTools.readString(reader);
        const message = BinTools.readString(reader);
        return new Failure_Chronicle(
            code,
            message,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_Chronicle_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_Chronicle_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Chronicle'
    public baboonTypeIdentifier() {
        return Failure_Chronicle_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_Chronicle_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_Chronicle_UEBACodec())
    public static get instance(): Failure_Chronicle_UEBACodec {
        return Failure_Chronicle_UEBACodec.lazyInstance.value
    }
}

export class Failure_Blabber implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Blabber' as const;
    private readonly _code: string;
    private readonly _message: string;
    private readonly _reason: string | undefined;

    constructor(code: string, message: string, reason: string | undefined) {
        this._code = code
        this._message = message
        this._reason = reason
    }

    public get code(): string {
        return this._code;
    }
    public get message(): string {
        return this._message;
    }
    public get reason(): string | undefined {
        return this._reason;
    }

    public toJSON(): Record<string, unknown> {
        return {
            code: this._code,
            message: this._message,
            reason: this._reason !== undefined ? this._reason : undefined
        };
    }

    public with(overrides: {code?: string; message?: string; reason?: string | undefined}): Failure_Blabber {
        return new Failure_Blabber(
            'code' in overrides ? overrides.code! : this._code,
            'message' in overrides ? overrides.message! : this._message,
            'reason' in overrides ? overrides.reason! : this._reason
        );
    }

    public static fromPlain(obj: {code: string; message: string; reason: string | undefined}): Failure_Blabber {
        return new Failure_Blabber(
            obj.code,
            obj.message,
            obj.reason
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_Blabber.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_Blabber.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Blabber'
    public baboonTypeIdentifier() {
        return Failure_Blabber.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Failure_Blabber.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Failure_Blabber.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Failure_Blabber.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_Blabber.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Failure_Blabber_JsonCodec {
        return Failure_Blabber_JsonCodec.instance
    }
    public static binCodec(): Failure_Blabber_UEBACodec {
        return Failure_Blabber_UEBACodec.instance
    }
}

export class Failure_Blabber_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Failure_Blabber): unknown {
        if (this !== Failure_Blabber_JsonCodec.lazyInstance.value) {
          return Failure_Blabber_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "code": value.code,
            "message": value.message,
            "reason": value.reason === undefined ? null : value.reason,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Failure_Blabber {
        if (this !== Failure_Blabber_JsonCodec .lazyInstance.value) {
            return Failure_Blabber_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Failure_Blabber (
            obj["code"] as string,
            obj["message"] as string,
            obj["reason"] === undefined || obj["reason"] === null ? undefined : obj["reason"] === undefined || obj["reason"] === null ? undefined : obj["reason"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_Blabber_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_Blabber_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Blabber'
    public baboonTypeIdentifier() {
        return Failure_Blabber_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_Blabber_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_Blabber_JsonCodec())
    public static get instance(): Failure_Blabber_JsonCodec {
        return Failure_Blabber_JsonCodec.lazyInstance.value
    }
}

export class Failure_Blabber_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Failure_Blabber, writer: BaboonBinWriter): void {
        if (this !== Failure_Blabber_UEBACodec.lazyInstance.value) {
            Failure_Blabber_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.code);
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
                BinTools.writeString(buffer, value.message);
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
                if (value.reason === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.reason);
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
            BinTools.writeString(writer, value.code);
            BinTools.writeString(writer, value.message);
            if (value.reason === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.reason);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Failure_Blabber {
        if (this !== Failure_Blabber_UEBACodec .lazyInstance.value) {
            return Failure_Blabber_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const code = BinTools.readString(reader);
        const message = BinTools.readString(reader);
        const reason = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new Failure_Blabber(
            code,
            message,
            reason,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_Blabber_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_Blabber_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Blabber'
    public baboonTypeIdentifier() {
        return Failure_Blabber_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_Blabber_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_Blabber_UEBACodec())
    public static get instance(): Failure_Blabber_UEBACodec {
        return Failure_Blabber_UEBACodec.lazyInstance.value
    }
}

export class Failure_Haystack implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Haystack' as const;
    private readonly _code: string;
    private readonly _message: string;
    private readonly _spans: Array<Span>;
    private readonly _currentRevision: number | undefined;

    constructor(code: string, message: string, spans: Array<Span>, currentRevision: number | undefined) {
        this._code = code
        this._message = message
        this._spans = spans
        this._currentRevision = currentRevision
    }

    public get code(): string {
        return this._code;
    }
    public get message(): string {
        return this._message;
    }
    public get spans(): Array<Span> {
        return this._spans;
    }
    public get currentRevision(): number | undefined {
        return this._currentRevision;
    }

    public toJSON(): Record<string, unknown> {
        return {
            code: this._code,
            message: this._message,
            spans: this._spans,
            currentRevision: this._currentRevision !== undefined ? this._currentRevision : undefined
        };
    }

    public with(overrides: {code?: string; message?: string; spans?: Array<Span>; currentRevision?: number | undefined}): Failure_Haystack {
        return new Failure_Haystack(
            'code' in overrides ? overrides.code! : this._code,
            'message' in overrides ? overrides.message! : this._message,
            'spans' in overrides ? overrides.spans! : this._spans,
            'currentRevision' in overrides ? overrides.currentRevision! : this._currentRevision
        );
    }

    public static fromPlain(obj: {code: string; message: string; spans: Array<Span>; currentRevision: number | undefined}): Failure_Haystack {
        return new Failure_Haystack(
            obj.code,
            obj.message,
            obj.spans,
            obj.currentRevision
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_Haystack.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_Haystack.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Haystack'
    public baboonTypeIdentifier() {
        return Failure_Haystack.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Failure_Haystack.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Failure_Haystack.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Failure_Haystack.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_Haystack.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Failure_Haystack_JsonCodec {
        return Failure_Haystack_JsonCodec.instance
    }
    public static binCodec(): Failure_Haystack_UEBACodec {
        return Failure_Haystack_UEBACodec.instance
    }
}

export class Failure_Haystack_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Failure_Haystack): unknown {
        if (this !== Failure_Haystack_JsonCodec.lazyInstance.value) {
          return Failure_Haystack_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "code": value.code,
            "message": value.message,
            "spans": Array.from(value.spans).map(item => Span_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "currentRevision": value.currentRevision === undefined ? null : value.currentRevision,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Failure_Haystack {
        if (this !== Failure_Haystack_JsonCodec .lazyInstance.value) {
            return Failure_Haystack_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Failure_Haystack (
            obj["code"] as string,
            obj["message"] as string,
            (obj["spans"] as unknown[]).map(item => Span_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["currentRevision"] === undefined || obj["currentRevision"] === null ? undefined : obj["currentRevision"] === undefined || obj["currentRevision"] === null ? undefined : BaboonJsonDecode.i32(obj["currentRevision"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_Haystack_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_Haystack_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Haystack'
    public baboonTypeIdentifier() {
        return Failure_Haystack_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_Haystack_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_Haystack_JsonCodec())
    public static get instance(): Failure_Haystack_JsonCodec {
        return Failure_Haystack_JsonCodec.lazyInstance.value
    }
}

export class Failure_Haystack_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Failure_Haystack, writer: BaboonBinWriter): void {
        if (this !== Failure_Haystack_UEBACodec.lazyInstance.value) {
            Failure_Haystack_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.code);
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
                BinTools.writeString(buffer, value.message);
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
                BinTools.writeI32(buffer, Array.from(value.spans).length);
            for (const item of value.spans) {
                Span_UEBACodec.instance.encode(ctx, item, buffer);
            }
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
                if (value.currentRevision === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.currentRevision);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.code);
            BinTools.writeString(writer, value.message);
            BinTools.writeI32(writer, Array.from(value.spans).length);
            for (const item of value.spans) {
                Span_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.currentRevision === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.currentRevision);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Failure_Haystack {
        if (this !== Failure_Haystack_UEBACodec .lazyInstance.value) {
            return Failure_Haystack_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const code = BinTools.readString(reader);
        const message = BinTools.readString(reader);
        const spans = Array.from({ length: BinTools.readCount(reader) }, () => Span_UEBACodec.instance.decode(ctx, reader));
        const currentRevision = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        return new Failure_Haystack(
            code,
            message,
            spans,
            currentRevision,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_Haystack_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_Haystack_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Haystack'
    public baboonTypeIdentifier() {
        return Failure_Haystack_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_Haystack_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_Haystack_UEBACodec())
    public static get instance(): Failure_Haystack_UEBACodec {
        return Failure_Haystack_UEBACodec.lazyInstance.value
    }
}

export class Failure_Manure implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Manure' as const;
    private readonly _requestId: string;
    private readonly _failure: ManagementFailure;

    constructor(requestId: string, failure: ManagementFailure) {
        this._requestId = requestId
        this._failure = failure
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get failure(): ManagementFailure {
        return this._failure;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            failure: this._failure
        };
    }

    public with(overrides: {requestId?: string; failure?: ManagementFailure}): Failure_Manure {
        return new Failure_Manure(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'failure' in overrides ? overrides.failure! : this._failure
        );
    }

    public static fromPlain(obj: {requestId: string; failure: ManagementFailure}): Failure_Manure {
        return new Failure_Manure(
            obj.requestId,
            obj.failure
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_Manure.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_Manure.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Manure'
    public baboonTypeIdentifier() {
        return Failure_Manure.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Failure_Manure.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Failure_Manure.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Failure_Manure.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_Manure.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Failure_Manure_JsonCodec {
        return Failure_Manure_JsonCodec.instance
    }
    public static binCodec(): Failure_Manure_UEBACodec {
        return Failure_Manure_UEBACodec.instance
    }
}

export class Failure_Manure_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Failure_Manure): unknown {
        if (this !== Failure_Manure_JsonCodec.lazyInstance.value) {
          return Failure_Manure_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "failure": ManagementFailure_JsonCodec.instance.encode(BaboonCodecContext.Default, value.failure),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Failure_Manure {
        if (this !== Failure_Manure_JsonCodec .lazyInstance.value) {
            return Failure_Manure_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Failure_Manure (
            obj["requestId"] as string,
            ManagementFailure_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["failure"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_Manure_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_Manure_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Manure'
    public baboonTypeIdentifier() {
        return Failure_Manure_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_Manure_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_Manure_JsonCodec())
    public static get instance(): Failure_Manure_JsonCodec {
        return Failure_Manure_JsonCodec.lazyInstance.value
    }
}

export class Failure_Manure_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Failure_Manure, writer: BaboonBinWriter): void {
        if (this !== Failure_Manure_UEBACodec.lazyInstance.value) {
            Failure_Manure_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ManagementFailure_UEBACodec.instance.encode(ctx, value.failure, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.requestId);
            ManagementFailure_UEBACodec.instance.encode(ctx, value.failure, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Failure_Manure {
        if (this !== Failure_Manure_UEBACodec .lazyInstance.value) {
            return Failure_Manure_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const failure = ManagementFailure_UEBACodec.instance.decode(ctx, reader);
        return new Failure_Manure(
            requestId,
            failure,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_Manure_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_Manure_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/[ponygirls.models.api/:#Failure]#Manure'
    public baboonTypeIdentifier() {
        return Failure_Manure_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_Manure_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_Manure_UEBACodec())
    public static get instance(): Failure_Manure_UEBACodec {
        return Failure_Manure_UEBACodec.lazyInstance.value
    }
}


export class Failure_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Failure): unknown {
        if (this !== Failure_JsonCodec.lazyInstance.value) {
          return Failure_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof Failure_Chronicle) {
                return { "Chronicle": Failure_Chronicle_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Failure_Blabber) {
                return { "Blabber": Failure_Blabber_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Failure_Haystack) {
                return { "Haystack": Failure_Haystack_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Failure_Manure) {
                return { "Manure": Failure_Manure_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Failure {
        if (this !== Failure_JsonCodec .lazyInstance.value) {
            return Failure_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Chronicle": return Failure_Chronicle_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Blabber": return Failure_Blabber_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Haystack": return Failure_Haystack_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Manure": return Failure_Manure_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonTypeIdentifier() {
        return Failure_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_JsonCodec())
    public static get instance(): Failure_JsonCodec {
        return Failure_JsonCodec.lazyInstance.value
    }
}

export class Failure_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Failure, writer: BaboonBinWriter): void {
        if (this !== Failure_UEBACodec.lazyInstance.value) {
            Failure_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof Failure_Chronicle) {
                BinTools.writeByte(writer, 0);
                Failure_Chronicle_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Failure_Blabber) {
                BinTools.writeByte(writer, 1);
                Failure_Blabber_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Failure_Haystack) {
                BinTools.writeByte(writer, 2);
                Failure_Haystack_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Failure_Manure) {
                BinTools.writeByte(writer, 3);
                Failure_Manure_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Failure {
        if (this !== Failure_UEBACodec .lazyInstance.value) {
            return Failure_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return Failure_Chronicle_UEBACodec.instance.decode(ctx, reader)
                case 1: return Failure_Blabber_UEBACodec.instance.decode(ctx, reader)
                case 2: return Failure_Haystack_UEBACodec.instance.decode(ctx, reader)
                case 3: return Failure_Manure_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Failure_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Failure_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonTypeIdentifier() {
        return Failure_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ponygirls.models.api/:#Failure'
    public baboonAdtTypeIdentifier() {
        return Failure_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_UEBACodec())
    public static get instance(): Failure_UEBACodec {
        return Failure_UEBACodec.lazyInstance.value
    }
}