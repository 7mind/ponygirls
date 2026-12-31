import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {Enrollment, Enrollment_JsonCodec, Enrollment_UEBACodec} from './Enrollment.js'

export class OpenEnrollments implements BaboonGeneratedLatest {
    private readonly _enrollments: Array<Enrollment>;

    constructor(enrollments: Array<Enrollment>) {
        this._enrollments = enrollments
    }

    public get enrollments(): Array<Enrollment> {
        return this._enrollments;
    }

    public toJSON(): Record<string, unknown> {
        return {
            enrollments: this._enrollments
        };
    }

    public with(overrides: {enrollments?: Array<Enrollment>}): OpenEnrollments {
        return new OpenEnrollments(
            'enrollments' in overrides ? overrides.enrollments! : this._enrollments
        );
    }

    public static fromPlain(obj: {enrollments: Array<Enrollment>}): OpenEnrollments {
        return new OpenEnrollments(
            obj.enrollments
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return OpenEnrollments.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return OpenEnrollments.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#OpenEnrollments'
    public baboonTypeIdentifier() {
        return OpenEnrollments.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return OpenEnrollments.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return OpenEnrollments.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return OpenEnrollments.BaboonMinReaderVersions
    }
    public static jsonCodec(): OpenEnrollments_JsonCodec {
        return OpenEnrollments_JsonCodec.instance
    }
    public static binCodec(): OpenEnrollments_UEBACodec {
        return OpenEnrollments_UEBACodec.instance
    }
}

export class OpenEnrollments_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: OpenEnrollments): unknown {
        if (this !== OpenEnrollments_JsonCodec.lazyInstance.value) {
          return OpenEnrollments_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "enrollments": Array.from(value.enrollments).map(item => Enrollment_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): OpenEnrollments {
        if (this !== OpenEnrollments_JsonCodec .lazyInstance.value) {
            return OpenEnrollments_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new OpenEnrollments (
            (obj["enrollments"] as unknown[]).map(item => Enrollment_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return OpenEnrollments_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return OpenEnrollments_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#OpenEnrollments'
    public baboonTypeIdentifier() {
        return OpenEnrollments_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new OpenEnrollments_JsonCodec())
    public static get instance(): OpenEnrollments_JsonCodec {
        return OpenEnrollments_JsonCodec.lazyInstance.value
    }
}

export class OpenEnrollments_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: OpenEnrollments, writer: BaboonBinWriter): void {
        if (this !== OpenEnrollments_UEBACodec.lazyInstance.value) {
            OpenEnrollments_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.enrollments).length);
            for (const item of value.enrollments) {
                Enrollment_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, Array.from(value.enrollments).length);
            for (const item of value.enrollments) {
                Enrollment_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): OpenEnrollments {
        if (this !== OpenEnrollments_UEBACodec .lazyInstance.value) {
            return OpenEnrollments_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const enrollments = Array.from({ length: BinTools.readCount(reader) }, () => Enrollment_UEBACodec.instance.decode(ctx, reader));
        return new OpenEnrollments(
            enrollments,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return OpenEnrollments_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return OpenEnrollments_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#OpenEnrollments'
    public baboonTypeIdentifier() {
        return OpenEnrollments_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new OpenEnrollments_UEBACodec())
    public static get instance(): OpenEnrollments_UEBACodec {
        return OpenEnrollments_UEBACodec.lazyInstance.value
    }
}